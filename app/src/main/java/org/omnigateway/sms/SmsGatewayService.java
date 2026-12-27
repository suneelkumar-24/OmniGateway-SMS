package org.omnigateway.sms;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.telephony.SmsManager;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Request;
import okhttp3.Response;

public class SmsGatewayService extends Service {
    private static final String TAG = "SmsGatewayService";
    private static final String CHANNEL_ID = "SMS_GATEWAY_CHANNEL";
    private static final int NOTIFICATION_ID = 786;

    private PowerManager.WakeLock wakeLock;
    private Thread workerThread;
    private final AtomicBoolean isRunning = new AtomicBoolean(false);

    public interface StatusListener {
        void onStatusUpdate(String status, int sentCount, int failedCount, String lastPhone);
        void onMessageDispatched(SmsLogItem logItem);
    }

    public static StatusListener statusListener = null;
    public static int sentTodayCount = 0;
    public static int failedTodayCount = 0;
    public static String lastSentRecipient = "None";
    public static boolean isServiceActive = false;
    public static int deliveredCount = 0;
    public static int notDeliveredCount = 0;
    private static final int SEND_RESULT_TIMEOUT_SECONDS = 90;

    private static final int SEND_OK = 0;
    private static final int SEND_FAILED = 1;
    private static final int SEND_UNCONFIRMED = 2; // SIM never answered: maybe an Android "allow SMS?" prompt

    // While the last SMS has no SIM answer, take no new jobs (they would all queue behind the same
    // prompt) and alert the person holding the phone. Released by the late answer or after 15 min.
    private static final String HOLD_TEXT = "Paused. Tap Allow on this phone's screen.";
    static volatile boolean holdForPrompt = false;
    private static volatile long holdSince = 0;
    private static final long HOLD_MAX_MS = 15 * 60 * 1000L;
    private static final String ALERT_CHANNEL_ID = "SMS_GATEWAY_ALERTS";
    private static final int ALERT_NOTIFICATION_ID = 787;

    public static synchronized String getDeviceId(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("SmsGatewayPrefs", Context.MODE_PRIVATE);
        String id = prefs.getString("device_id", null);
        if (id == null || id.trim().isEmpty()) {
            id = "DEV-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            prefs.edit().putString("device_id", id).apply();
        }
        return id;
    }

    public static synchronized String getDeviceName(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("SmsGatewayPrefs", Context.MODE_PRIVATE);
        String defaultName = Build.MANUFACTURER.toUpperCase(Locale.ROOT) + " " + Build.MODEL;
        return prefs.getString("device_name", defaultName);
    }

    /** Ensure the foreground service is running so work continues even when the app UI is closed. */
    public static void ensureRunning(Context context) {
        Context appCtx = context.getApplicationContext();
        appCtx.getSharedPreferences("SmsGatewayPrefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("user_stopped", false)
                .apply();
        if (isServiceActive) return;
        Intent intent = new Intent(appCtx, SmsGatewayService.class);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appCtx.startForegroundService(intent);
            } else {
                appCtx.startService(intent);
            }
        } catch (Exception e) {
            Log.w(TAG, "Unable to start foreground service: " + e.getMessage());
        }
    }

    /** Update the persistent notification text from background workers such as OfflineCampaignManager. */
    public static void updateForegroundStatus(Context context, String text) {
        Context appCtx = context.getApplicationContext();
        NotificationManager manager = (NotificationManager) appCtx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        Intent notificationIntent = new Intent(appCtx, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                appCtx, 0, notificationIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        Notification notification = new NotificationCompat.Builder(appCtx, CHANNEL_ID)
                .setContentTitle("OmniGateway SMS")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .build();
        manager.notify(NOTIFICATION_ID, notification);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();

        PowerManager powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (powerManager != null) {
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SmsGateway::WakeLock");
            wakeLock.acquire();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        getSharedPreferences("SmsGatewayPrefs", MODE_PRIVATE)
                .edit()
                .putBoolean("user_stopped", false)
                .apply();

        if (!isRunning.get()) {
            isRunning.set(true);
            isServiceActive = true;
            startForeground(NOTIFICATION_ID, buildNotification("Listening for outgoing SMS queue..."));
            startPollingThread();
        }
        // Watchdog: phones like Vivo/Tecno kill the service when the app is swiped away
        AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + WATCHDOG_MS, WATCHDOG_MS, restartIntent(this));
        }
        return START_STICKY;
    }

    private static final long WATCHDOG_MS = 15 * 60 * 1000L;

    static PendingIntent restartIntent(Context context) {
        Intent intent = new Intent(context, BootReceiver.class).setAction(BootReceiver.ACTION_RESTART);
        return PendingIntent.getBroadcast(context, 9001, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Restart shortly after being killed, unless the owner pressed STOP. */
    private void scheduleRestart() {
        if (getSharedPreferences("SmsGatewayPrefs", MODE_PRIVATE).getBoolean("user_stopped", false)) return;
        AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long at = SystemClock.elapsedRealtime() + 2000;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, restartIntent(this));
        } else {
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, restartIntent(this));
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        scheduleRestart();
    }

    private void startPollingThread() {
        workerThread = new Thread(() -> {
            SharedPreferences prefs = getSharedPreferences("SmsGatewayPrefs", MODE_PRIVATE);
            while (isRunning.get()) {
                String serverUrl = prefs.getString("server_url", "");
                String token = prefs.getString("token", "");
                int defaultDelay = prefs.getInt("delay_seconds", MainActivity.DEFAULT_DELAY);

                if (serverUrl == null || serverUrl.trim().isEmpty() || "none".equalsIgnoreCase(serverUrl.trim())) {
                    if (statusListener != null) {
                        statusListener.onStatusUpdate("Ready. No server connected yet.", sentTodayCount, failedTodayCount, lastSentRecipient);
                    }
                    try {
                        Thread.sleep(Math.max(2, defaultDelay) * 1000L);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                    continue;
                }

                int batteryLevel = getBatteryLevel();
                String deviceId = getDeviceId(this);
                String deviceName = getDeviceName(this);

                // Settle an SMS left half-done by a crash, then upload results saved while offline
                InFlightStore.recover(getApplicationContext());
                ReportUploader.flushQueue(getApplicationContext());
                int pendingReports = ReportUploader.queueSize(getApplicationContext())
                        + (InFlightStore.has(getApplicationContext()) ? 1 : 0);

                if (holdForPrompt && System.currentTimeMillis() - holdSince > HOLD_MAX_MS) {
                    releaseHold(getApplicationContext());
                }

                // Ask for an SMS only when it can go out now, so the server never hands over one that must wait
                RateLimitManager.LimitResult ready = RateLimitManager.canSendNow(getApplicationContext());
                if (holdForPrompt || !ready.allowed) {
                    if (statusListener != null) {
                        statusListener.onStatusUpdate(holdForPrompt ? HOLD_TEXT : "Waiting: " + ready.reason,
                                sentTodayCount, failedTodayCount, lastSentRecipient);
                    }
                    try {
                        Thread.sleep(Math.max(2, defaultDelay) * 1000L);
                    } catch (InterruptedException e) {
                        break;
                    }
                    continue;
                }

                try {
                    int w1Mins = Math.max(1, prefs.getInt("window1_mins", RateLimitManager.DEFAULT_W1_MINS));
                    int w1Limit = prefs.getInt("window1_limit", prefs.getInt("limit_15m", RateLimitManager.DEFAULT_W1_LIMIT));
                    int w2Hours = Math.max(1, prefs.getInt("window2_hours", RateLimitManager.DEFAULT_W2_HOURS));
                    int w2Limit = prefs.getInt("window2_limit", prefs.getInt("limit_1h", RateLimitManager.DEFAULT_W2_LIMIT));
                    int w3Hours = Math.max(1, prefs.getInt("window3_hours", RateLimitManager.DEFAULT_W3_HOURS));
                    int w3Limit = prefs.getInt("window3_limit", prefs.getInt("limit_24h", RateLimitManager.DEFAULT_W3_LIMIT));

                    String basePollUrl = PortalUrlHelper.resolvePollUrl(serverUrl);
                    if (basePollUrl.isEmpty()) {
                        if (statusListener != null) {
                            statusListener.onStatusUpdate("The server URL is not valid. Check the Connect tab.", sentTodayCount, failedTodayCount, lastSentRecipient);
                        }
                        try {
                            Thread.sleep(Math.max(2, defaultDelay) * 1000L);
                        } catch (InterruptedException ignored) {
                            break;
                        }
                        continue;
                    }
                    String query = (prefs.getBoolean(PortalHttp.PREF_TOKEN_IN_URL, false)
                                    ? "token=" + URLEncoder.encode(token, "UTF-8") + "&" : "")
                            + "battery=" + batteryLevel
                            + "&device_id=" + URLEncoder.encode(deviceId, "UTF-8")
                            + "&device_name=" + URLEncoder.encode(deviceName, "UTF-8")
                            + "&model=" + URLEncoder.encode(Build.MODEL, "UTF-8")
                            + "&pending_reports=" + pendingReports
                            + "&w1_mins=" + w1Mins + "&w1_limit=" + w1Limit
                            + "&w2_hours=" + w2Hours + "&w2_limit=" + w2Limit
                            + "&w3_hours=" + w3Hours + "&w3_limit=" + w3Limit
                            + healthParams();
                    String pollEndpoint = PortalUrlHelper.appendQueryParam(basePollUrl, query);

                    Request request = PortalHttp.request(pollEndpoint, prefs)
                            .get()
                            .build();

                    try (Response response = PortalHttp.CLIENT.newCall(request).execute()) {
                        if (response.isSuccessful() && response.body() != null) {
                            String bodyString = response.body().string();
                            JsonObject json = JsonParser.parseString(bodyString).getAsJsonObject();

                            JsonObject job = null;
                            if (json.has("has_job") && json.get("has_job").getAsBoolean() && json.has("job") && json.get("job").isJsonObject()) {
                                job = json.getAsJsonObject("job");
                            } else if (json.has("job") && json.get("job").isJsonObject()) {
                                job = json.getAsJsonObject("job");
                            } else if (extractJobField(json, "recipient", "phone", "to", "number", "mobile") != null
                                    && extractJobField(json, "message", "text", "msg", "body") != null) {
                                job = json;
                            }

                            if (job != null) {
                                String recipient = extractJobField(job, "recipient", "phone", "to", "number", "mobile");
                                String message = extractJobField(job, "message", "text", "msg", "body");
                                if (recipient == null || message == null || recipient.isEmpty() || message.isEmpty()) {
                                    Log.w(TAG, "Skipped invalid job payload missing recipient/message.");
                                    Thread.sleep(defaultDelay * 1000L);
                                    continue;
                                }
                                int jobId = (job.has("id") && !job.get("id").isJsonNull())
                                        ? JobIds.toLocal(getApplicationContext(), job.get("id"))
                                        : JobIds.newOfflineId();
                                int safeDelay = (job.has("safe_delay_seconds") && !job.get("safe_delay_seconds").isJsonNull())
                                        ? job.get("safe_delay_seconds").getAsInt()
                                        : defaultDelay;

                                Log.i(TAG, "Dispatching SMS to: " + recipient + " (Job ID: " + jobId + ")");

                                // Check User-Configured Rate Limiting Shield on the device
                                RateLimitManager.LimitResult check = RateLimitManager.canSendNow(getApplicationContext());
                                while (!check.allowed && isRunning.get()) {
                                    Log.w(TAG, "Device Limit Cooldown active: " + check.reason);
                                    if (statusListener != null) {
                                        statusListener.onStatusUpdate("Waiting: " + check.reason, sentTodayCount, failedTodayCount, lastSentRecipient);
                                    }
                                    Thread.sleep(Math.min(check.waitSeconds, 30) * 1000L);
                                    check = RateLimitManager.canSendNow(getApplicationContext());
                                }

                                InFlightStore.begin(getApplicationContext(), jobId, recipient, message);
                                StringBuilder errorHolder = new StringBuilder();
                                int sendResult = sendNativeSms(jobId, recipient, message, errorHolder);
                                boolean sendOk = sendResult == SEND_OK;
                                boolean unconfirmed = sendResult == SEND_UNCONFIRMED;

                                String ackError = sendOk ? null : (errorHolder.length() > 0 ? errorHolder.toString() : "Android SmsManager send failure");

                                // Log locally first: a fast delivery report may arrive while the ack is in flight
                                String timestamp = new SimpleDateFormat("hh:mm:ss a, dd MMM", Locale.getDefault()).format(new Date());
                                SmsLogItem logItem = new SmsLogItem(jobId, recipient, message, sendOk, sendOk ? null : ackError, timestamp);
                                if (unconfirmed) logItem.delivery = "unconfirmed";
                                LocalLogManager.addLog(getApplicationContext(), logItem);

                                // Report to server (kept on the phone if offline), then the job is settled.
                                // No SIM answer is reported as "unknown", never as failed: the SMS may still go
                                // out once someone taps the prompt, and a retry would then send it twice.
                                acknowledgeJob(jobId, sendOk ? "sent" : (unconfirmed ? "unknown" : "failed"), ackError, deviceId, deviceName);
                                InFlightStore.clear(getApplicationContext());

                                if (unconfirmed) {
                                    startHold();
                                    lastSentRecipient = recipient + " (Not confirmed yet)";
                                    if (statusListener != null) {
                                        statusListener.onStatusUpdate(HOLD_TEXT, sentTodayCount, failedTodayCount, lastSentRecipient);
                                        statusListener.onMessageDispatched(logItem);
                                    }
                                } else if (sendOk) {
                                    RateLimitManager.recordSent(getApplicationContext());
                                    sentTodayCount++;
                                    lastSentRecipient = recipient + " (Sent, awaiting delivery report)";
                                    updateNotification("Sent " + sentTodayCount + " SMS | Last: " + recipient);
                                    if (statusListener != null) {
                                        statusListener.onStatusUpdate("Sending SMS from your server.", sentTodayCount, failedTodayCount, recipient);
                                        statusListener.onMessageDispatched(logItem);
                                    }
                                } else {
                                    failedTodayCount++;
                                    lastSentRecipient = recipient + " (Failed: " + ackError + ")";
                                    if (statusListener != null) {
                                        statusListener.onStatusUpdate("SMS failed: " + ackError, sentTodayCount, failedTodayCount, lastSentRecipient);
                                        statusListener.onMessageDispatched(logItem);
                                    }
                                }

                                // Respect anti-spam delay between individual messages
                                Thread.sleep(safeDelay * 1000L);
                                continue;
                            } else {
                                if (statusListener != null) {
                                    statusListener.onStatusUpdate("Online. Waiting for SMS from your server.",
                                            sentTodayCount, failedTodayCount, lastSentRecipient);
                                }
                            }
                        } else {
                            Log.w(TAG, "Poll unsuccessful: HTTP " + response.code());
                            if (statusListener != null) {
                                statusListener.onStatusUpdate(response.code() == 401 || response.code() == 403
                                                ? "Your server refused the token (HTTP " + response.code() + ")."
                                                : "Your server returned an error (HTTP " + response.code() + ").",
                                        sentTodayCount, failedTodayCount, lastSentRecipient);
                            }
                        }
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Network or polling error (Offline/Wi-Fi Disconnected): " + e.getMessage());
                    if (statusListener != null) {
                        int saved = ReportUploader.queueSize(getApplicationContext());
                        statusListener.onStatusUpdate("Cannot reach your server. Check the internet and the server." + (saved > 0 ? " " + saved + " results are saved and will upload." : ""),
                                sentTodayCount, failedTodayCount, lastSentRecipient);
                    }
                }

                // Idle sleep before next poll
                try {
                    Thread.sleep(defaultDelay * 1000L);
                } catch (InterruptedException e) {
                    break;
                }
            }
        });
        workerThread.start();
    }

    private static String extractJobField(JsonObject obj, String... keys) {
        for (String key : keys) {
            if (obj.has(key) && !obj.get(key).isJsonNull()) {
                try {
                    String v = obj.get(key).getAsString();
                    if (v != null && !v.trim().isEmpty()) {
                        return v.trim();
                    }
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    public static PendingIntent staticResultIntent(Context context, String action, int jobId, int part, int parts) {
        Intent intent = new Intent(context, SmsResultReceiver.class);
        intent.setAction(action);
        intent.putExtra(SmsResultReceiver.EXTRA_JOB_ID, jobId);
        intent.putExtra(SmsResultReceiver.EXTRA_PART, part);
        intent.putExtra(SmsResultReceiver.EXTRA_PARTS, parts);
        int requestCode = jobId * 50 + part;
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        return PendingIntent.getBroadcast(context, requestCode, intent, flags);
    }

    public static int sendDirectSms(Context context, int jobId, String phone, String text, StringBuilder errorHolder) {
        return sendDirectSms(context, jobId, phone, text, null, errorHolder);
    }

    public static int sendDirectSms(Context context, int jobId, String phone, String text, Integer preferredSim, StringBuilder errorHolder) {
        try {
            // 1. Format the number for the user's country
            String cleanPhone = PhoneFormat.forSending(context, phone);

            // 2. Resolve SmsManager (Smart Dual-SIM aware)
            SmsManager smsManager = DualSimManager.resolveSmsManager(context, preferredSim);
            if (smsManager == null) {
                errorHolder.append("Unable to obtain Android SmsManager instance");
                return SEND_FAILED;
            }

            // 3. One SENT + one DELIVERED callback per part, so we report what really happened
            ArrayList<String> parts = smsManager.divideMessage(text);
            int partCount = Math.max(1, parts.size());
            SmsResultReceiver.SendTracker tracker = SmsResultReceiver.startTracking(jobId, partCount);
            ArrayList<PendingIntent> sentIntents = new ArrayList<>();
            ArrayList<PendingIntent> deliveryIntents = new ArrayList<>();
            for (int i = 0; i < partCount; i++) {
                sentIntents.add(staticResultIntent(context, SmsResultReceiver.ACTION_SENT, jobId, i, partCount));
                deliveryIntents.add(staticResultIntent(context, SmsResultReceiver.ACTION_DELIVERED, jobId, i, partCount));
            }

            try {
                if (parts.size() > 1) {
                    smsManager.sendMultipartTextMessage(cleanPhone, null, parts, sentIntents, deliveryIntents);
                } else {
                    smsManager.sendTextMessage(cleanPhone, null, text, sentIntents.get(0), deliveryIntents.get(0));
                }

                // 4. Wait for the SIM/operator verdict (no balance, no signal, blocked...)
                boolean answered = tracker.latch.await(SEND_RESULT_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
                if (!answered) {
                    synchronized (tracker) {
                        if (tracker.latch.getCount() == 0) {
                            answered = true; // the answer arrived just now
                        } else {
                            tracker.late = true; // SmsResultReceiver reports the answer if it comes later
                        }
                    }
                }
                if (!answered) {
                    errorHolder.append("No answer from SIM within ").append(SEND_RESULT_TIMEOUT_SECONDS)
                            .append("s - not known yet if it was sent (Android allow-SMS prompt on the phone, or no signal). Updates automatically when the SIM answers.");
                    return SEND_UNCONFIRMED;
                }
                if (tracker.error != null) {
                    errorHolder.append(tracker.error);
                    return SEND_FAILED;
                }
            } finally {
                if (!tracker.late) {
                    SmsResultReceiver.stopTracking(jobId);
                }
            }

            Log.i(TAG, "SMS accepted by operator for " + cleanPhone + " (job " + jobId + "), waiting for delivery report");
            return SEND_OK;
        } catch (SecurityException se) {
            Log.e(TAG, "SMS Permission Denied: " + se.getMessage());
            errorHolder.append("Permission Denied: Please grant SMS permission in App Info");
            return SEND_FAILED;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            // The SMS was already handed to Android, so it may still go out
            errorHolder.append("Gateway stopped while sending - not known if it was sent");
            return SEND_UNCONFIRMED;
        } catch (Exception e) {
            Log.e(TAG, "SmsManager Exception: " + e.getMessage(), e);
            errorHolder.append(e.getClass().getSimpleName()).append(": ").append(e.getMessage());
            return SEND_FAILED;
        }
    }

    private int sendNativeSms(int jobId, String phone, String text, StringBuilder errorHolder) {
        return sendDirectSms(this, jobId, phone, text, errorHolder);
    }

    /** Health snapshot sent with every poll so the admin panel can show what is wrong on the phone. */
    private String healthParams() {
        boolean permSms = ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED;
        boolean batteryOptOff = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            batteryOptOff = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        }
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {}
        try {
            return "&perm_sms=" + (permSms ? 1 : 0)
                    + "&sim_ready=" + (isSimReady() ? 1 : 0)
                    + "&battery_opt_off=" + (batteryOptOff ? 1 : 0)
                    + "&charging=" + (isCharging() ? 1 : 0)
                    + "&hold=" + (holdForPrompt ? 1 : 0)
                    + "&app_version=" + URLEncoder.encode(version == null ? "" : version, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private boolean isSimReady() {
        try {
            TelephonyManager tm = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return false;
            if (tm.getSimState() == TelephonyManager.SIM_STATE_READY) return true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                for (int slot = 0; slot < 2; slot++) {
                    if (tm.getSimState(slot) == TelephonyManager.SIM_STATE_READY) return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    private boolean isCharging() {
        try {
            Intent batteryIntent = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            return batteryIntent != null && batteryIntent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private void startHold() {
        holdSince = System.currentTimeMillis();
        holdForPrompt = true;
        showAlert(this,
                "SMS paused: please check this phone",
                "If Android is asking to allow SMS, tap Always allow. If not, check the SIM has signal and credit.");
    }

    private static void releaseHold(Context context) {
        holdForPrompt = false;
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.cancel(ALERT_NOTIFICATION_ID);
        }
    }

    private static void showAlert(Context context, String title, String text) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(ALERT_CHANNEL_ID, "SMS Gateway Alerts", NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("Tells the phone owner when SMS sending needs their action");
            manager.createNotificationChannel(channel);
        }
        PendingIntent openApp = PendingIntent.getActivity(context, 1, new Intent(context, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification alert = new NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openApp)
                .setAutoCancel(true)
                .build();
        manager.notify(ALERT_NOTIFICATION_ID, alert);
    }

    /** The SIM finally answered for an SMS earlier reported as "unknown" (runs off the main thread). */
    static void onLateSendResult(Context context, int jobId, String error) {
        boolean sent = error == null;
        LocalLogManager.resolveSend(context, jobId, sent, error);

        JsonObject payload = new JsonObject();
        payload.addProperty("job_id", jobId);
        payload.addProperty("status", sent ? "sent" : "failed");
        payload.addProperty("device_id", getDeviceId(context));
        payload.addProperty("device_name", getDeviceName(context));
        payload.addProperty("delivery_tracking", true);
        if (error != null) payload.addProperty("error", error);
        if (!JobIds.isOffline(jobId)) ReportUploader.submit(context, payload);

        if (sent) sentTodayCount++; else failedTodayCount++;
        releaseHold(context);
        StatusListener listener = statusListener;
        if (listener != null) {
            listener.onMessageDispatched(null);
        }
    }

    private PendingIntent resultIntent(String action, int jobId, int part, int parts) {
        return staticResultIntent(this, action, jobId, part, parts);
    }

    private SmsManager resolveSmsManager() {
        return DualSimManager.resolveSmsManager(this);
    }

    /** Called by SmsResultReceiver when the operator's final delivery report arrives. */
    static void onDeliveryReport(int jobId, boolean delivered, String reason) {
        if (delivered) {
            deliveredCount++;
        } else {
            notDeliveredCount++;
        }
        StatusListener listener = statusListener;
        if (listener != null) {
            listener.onMessageDispatched(null);
        }
    }

    private void acknowledgeJob(int jobId, String status, String error, String deviceId, String deviceName) {
        JsonObject payload = new JsonObject();
        payload.addProperty("job_id", jobId);
        payload.addProperty("status", status);
        payload.addProperty("device_id", deviceId);
        payload.addProperty("device_name", deviceName);
        payload.addProperty("delivery_tracking", true);
        if (error != null) payload.addProperty("error", error);
        // Never lost: if the internet is down this waits on the phone and is sent on reconnect
        ReportUploader.submit(getApplicationContext(), payload);
    }

    private int getBatteryLevel() {
        try {
            Intent batteryIntent = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (batteryIntent != null) {
                int level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (level >= 0 && scale > 0) {
                    return (level * 100) / scale;
                }
            }
        } catch (Exception ignored) {}
        return 100;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "OmniGateway SMS",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Maintains background connection for OmniGateway SMS");
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification(String text) {
        Intent notificationIntent = new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this, 0, notificationIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("OmniGateway SMS")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .build();
    }

    private void updateNotification(String text) {
        NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.notify(NOTIFICATION_ID, buildNotification(text));
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        isRunning.set(false);
        isServiceActive = false;
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        stopForeground(true);
        scheduleRestart();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
