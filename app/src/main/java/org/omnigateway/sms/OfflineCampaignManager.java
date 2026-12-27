package org.omnigateway.sms;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;

import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Offline Campaign Manager: Imports CSV/Excel/Text contacts, populates template variables,
 * and executes throttled bulk campaigns completely offline with 0 server dependence.
 */
public class OfflineCampaignManager {

    private static final String TAG = "CampaignManager";

    public static class RecipientItem {
        public final String phone;
        public final Map<String, String> data;
        public boolean sent = false;
        public boolean failed = false;
        public String error = null;

        public RecipientItem(String phone, Map<String, String> data) {
            this.phone = phone;
            this.data = data;
        }
    }

    public interface CampaignCallback {
        void onProgress(int sent, int failed, int total, String currentPhone);
        void onCampaignStatus(String statusText);
        void onCampaignCompleted(int sent, int failed, int total);
    }

    private static final List<RecipientItem> recipientsList = new ArrayList<>();
    private static final List<String> availableHeaders = new ArrayList<>();
    private static Thread campaignThread = null;
    private static final AtomicBoolean isRunning = new AtomicBoolean(false);
    private static final AtomicBoolean isPaused = new AtomicBoolean(false);
    private static CampaignCallback callback = null;

    public static void setCallback(CampaignCallback cb) {
        callback = cb;
    }

    public static List<String> getAvailableHeaders() {
        return new ArrayList<>(availableHeaders);
    }

    /** Data of the first row, for the message preview. */
    static Map<String, String> firstRow() {
        return recipientsList.isEmpty() ? null : recipientsList.get(0).data;
    }

    static int rowsWithBlank(String template) {
        int count = 0;
        for (RecipientItem item : recipientsList) {
            if (MessageTemplate.hasBlank(template, item.data)) count++;
        }
        return count;
    }

    public static int getRecipientsCount() {
        return recipientsList.size();
    }

    /**
     * Load recipients directly from REST API / Web Dashboard JSON payload.
     */
    public static synchronized int loadFromList(List<RecipientItem> items) {
        recipientsList.clear();
        availableHeaders.clear();
        if (items != null) {
            recipientsList.addAll(items);
        }
        return recipientsList.size();
    }

    public static List<String> getPreviewNumbers(int limit) {
        List<String> preview = new ArrayList<>();
        int count = Math.min(Math.max(0, limit), recipientsList.size());
        for (int i = 0; i < count; i++) {
            preview.add(recipientsList.get(i).phone);
        }
        return preview;
    }

    /**
     * Parse an Excel (.xlsx) or CSV/Text file from Uri.
     * Always extracts exact phone numbers from Column A.
     */
    public static int loadFromUri(Context context, Uri fileUri) throws Exception {
        recipientsList.clear();
        availableHeaders.clear();

        String displayName = resolveDisplayName(context, fileUri);
        try (InputStream is = context.getContentResolver().openInputStream(fileUri)) {
            SpreadsheetColumnAParser.ParseResult result = SpreadsheetColumnAParser.parse(is, displayName);
            availableHeaders.addAll(result.headers);
            for (SpreadsheetColumnAParser.ParsedRow row : result.rows) {
                recipientsList.add(new RecipientItem(row.phone, row.data));
            }
        }

        return recipientsList.size();
    }

    public static String resolveDisplayName(Context context, Uri uri) {
        if (uri == null) return "";
        String name = "";
        if ("content".equalsIgnoreCase(uri.getScheme())) {
            try (Cursor cursor = context.getContentResolver().query(uri, null, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (nameIndex >= 0) {
                        name = cursor.getString(nameIndex);
                    }
                }
            } catch (Exception ignored) {}
        }
        if (name == null || name.isEmpty()) {
            String path = uri.getLastPathSegment();
            if (path != null) name = path;
        }
        return name == null ? "" : name;
    }

    /**
     * Start the bulk dispatch campaign with automatic custom limit compliance.
     */
    public static void startCampaign(Context context, String messageTemplate) {
        startCampaign(context, messageTemplate, null);
    }

    public static void startCampaign(Context context, String messageTemplate, String simMode) {
        if (isRunning.get() || recipientsList.isEmpty()) return;

        final Context appContext = context.getApplicationContext();
        if (simMode != null && !simMode.trim().isEmpty()) {
            appContext.getSharedPreferences("SmsGatewayPrefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("sim_selection_mode", simMode.trim())
                    .apply();
        }
        // Keep Foreground Service + WakeLock alive so campaign keeps sending even when app is closed
        SmsGatewayService.ensureRunning(appContext);

        isRunning.set(true);
        isPaused.set(false);

        campaignThread = new Thread(() -> {
            int total = recipientsList.size();
            int sent = 0;
            int failed = 0;

            Log.i(TAG, "Starting offline bulk campaign for " + total + " recipients...");
            if (callback != null) callback.onCampaignStatus("Starting campaign (" + total + " contacts)...");
            SmsGatewayService.updateForegroundStatus(appContext, "Excel campaign started (0/" + total + ")");

            for (int i = 0; i < total; i++) {
                if (!isRunning.get()) {
                    if (callback != null) callback.onCampaignStatus("Campaign stopped by user.");
                    SmsGatewayService.updateForegroundStatus(appContext, "Excel campaign stopped (" + sent + "/" + total + " sent)");
                    break;
                }

                while (isPaused.get() && isRunning.get()) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException ignored) {}
                }

                RecipientItem item = recipientsList.get(i);
                if (item.sent) {
                    sent++;
                    continue;
                }

                // 1. Check User-Configured Rate Limiting Shield
                RateLimitManager.LimitResult check = RateLimitManager.canSendNow(appContext);
                while (!check.allowed && isRunning.get()) {
                    String holdMsg = "Paused: " + check.reason + " (Waiting " + check.waitSeconds + "s)";
                    Log.w(TAG, holdMsg);
                    if (callback != null) callback.onCampaignStatus(holdMsg);
                    SmsGatewayService.updateForegroundStatus(appContext, holdMsg);

                    try {
                        Thread.sleep(Math.min(check.waitSeconds, 30) * 1000L);
                    } catch (InterruptedException ignored) {}

                    check = RateLimitManager.canSendNow(appContext);
                }

                if (!isRunning.get()) break;

                // 2. Generate personalized message (supports {name}, {{name}} and {$name})
                String msg = MessageTemplate.fill(messageTemplate, item.data);

                // 3. Dispatch SMS
                if (callback != null) {
                    callback.onProgress(sent, failed, total, item.phone);
                    callback.onCampaignStatus("Dispatching to " + item.phone + " (" + (i + 1) + "/" + total + ")...");
                }

                int jobId = JobIds.newOfflineId();
                StringBuilder errorHolder = new StringBuilder();
                int result = SmsGatewayService.sendDirectSms(appContext, jobId, item.phone, msg, errorHolder);
                String nowStr = new SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(new Date());

                if (result == 0) { // Success
                    item.sent = true;
                    sent++;
                    RateLimitManager.recordSent(appContext);
                    SmsGatewayService.sentTodayCount++;
                    SmsGatewayService.lastSentRecipient = item.phone;
                    LocalLogManager.addLog(appContext, new SmsLogItem(jobId, item.phone, msg, true, null, nowStr));
                } else {
                    item.failed = true;
                    item.error = errorHolder.toString();
                    failed++;
                    SmsGatewayService.failedTodayCount++;
                    LocalLogManager.addLog(appContext, new SmsLogItem(jobId, item.phone, msg, false, errorHolder.toString(), nowStr));
                }

                SmsGatewayService.updateForegroundStatus(appContext, "Campaign: " + sent + "/" + total + " sent | Last: " + item.phone);

                if (callback != null) {
                    callback.onProgress(sent, failed, total, item.phone);
                }

                // 4. Safe Delay between messages with natural human jitter
                int safeDelay = RateLimitManager.getCalculatedDelaySeconds(appContext);
                try {
                    Thread.sleep(safeDelay * 1000L);
                } catch (InterruptedException e) {
                    break;
                }
            }

            isRunning.set(false);
            SmsGatewayService.updateForegroundStatus(appContext, "Campaign done: " + sent + " sent, " + failed + " failed");
            if (callback != null) {
                callback.onCampaignCompleted(sent, failed, total);
                callback.onCampaignStatus("Campaign Finished! Sent: " + sent + ", Failed: " + failed);
            }
        });

        campaignThread.start();
    }

    public static void pauseCampaign() {
        isPaused.set(true);
        if (callback != null) callback.onCampaignStatus("Campaign paused.");
    }

    public static void resumeCampaign() {
        isPaused.set(false);
        if (callback != null) callback.onCampaignStatus("Campaign resumed.");
    }

    public static void stopCampaign() {
        isRunning.set(false);
        isPaused.set(false);
        if (campaignThread != null) {
            campaignThread.interrupt();
        }
        if (callback != null) callback.onCampaignStatus("Campaign stopped.");
    }

    public static boolean isRunning() {
        return isRunning.get();
    }

    public static boolean isPaused() {
        return isPaused.get();
    }
}
