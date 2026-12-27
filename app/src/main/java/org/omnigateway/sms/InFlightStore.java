package org.omnigateway.sms;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.util.Log;

import androidx.core.content.ContextCompat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Remembers the one SMS currently being sent. If the app is killed or the phone restarts
 * mid-send, the next start checks the phone's own SMS store to find out what really happened
 * instead of guessing - so the server is never told "sent" or "failed" without evidence.
 */
public class InFlightStore {
    private static final String TAG = "InFlightStore";
    private static final String PREFS = "SmsGatewayPrefs";
    private static final String KEY = "inflight_job";

    // android.provider.Telephony.Sms message types
    private static final int TYPE_SENT = 2;
    private static final int TYPE_FAILED = 5;

    public static synchronized void begin(Context context, int jobId, String phone, String message) {
        JsonObject job = new JsonObject();
        job.addProperty("job_id", jobId);
        job.addProperty("phone", phone);
        job.addProperty("message", message);
        job.addProperty("started_at", System.currentTimeMillis());
        // commit(), not apply(): this must be on disk before the SIM starts sending
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, job.toString()).commit();
    }

    public static synchronized void clear(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).commit();
    }

    public static synchronized boolean has(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(KEY);
    }

    /** Resolve an SMS left half-done by a previous run. Safe to call when there is none. */
    public static synchronized void recover(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String json = prefs.getString(KEY, null);
        if (json == null) return;

        JsonObject job;
        try {
            job = JsonParser.parseString(json).getAsJsonObject();
        } catch (Exception e) {
            clear(context);
            return;
        }
        int jobId = job.get("job_id").getAsInt();
        String phone = job.get("phone").getAsString();
        String message = job.get("message").getAsString();
        long startedAt = job.get("started_at").getAsLong();

        String status;
        String error = null;
        int type = findInPhoneSmsStore(context, phone, message, startedAt);
        if (type == TYPE_SENT) {
            status = "sent";
        } else if (type == TYPE_FAILED) {
            status = "failed";
            error = "Phone's Sent box shows this SMS failed (app was restarted while sending)";
        } else if (type == -2) {
            status = "unknown";
            error = "App was closed while sending and has no permission to read the phone's Sent box to verify";
        } else {
            status = "unknown";
            error = "App was closed while sending; SMS not found as sent in the phone's Sent box";
        }
        Log.i(TAG, "Recovered job " + jobId + " as " + status);

        JsonObject payload = new JsonObject();
        payload.addProperty("job_id", jobId);
        payload.addProperty("status", status);
        payload.addProperty("delivery_tracking", true);
        payload.addProperty("device_id", SmsGatewayService.getDeviceId(context));
        payload.addProperty("device_name", SmsGatewayService.getDeviceName(context));
        if (error != null) payload.addProperty("error", error);
        ReportUploader.submit(context, payload);

        String timestamp = new SimpleDateFormat("hh:mm:ss a, dd MMM", Locale.getDefault()).format(new Date(startedAt));
        SmsLogItem item = new SmsLogItem(jobId, phone, message, "sent".equals(status), error, timestamp);
        LocalLogManager.addLog(context, item);
        clear(context);
    }

    /**
     * Returns the SMS store type (2 = sent, 5 = failed, ...), -1 if not found, -2 if no permission.
     * Android saves SMS sent by any app into this store, so it is the phone's own record.
     */
    private static int findInPhoneSmsStore(Context context, String phone, String message, long startedAt) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            return -2;
        }
        String digits = phone.replaceAll("[^0-9]", "");
        String last10 = digits.length() > 10 ? digits.substring(digits.length() - 10) : digits;
        try (Cursor c = context.getContentResolver().query(
                Uri.parse("content://sms"),
                new String[]{"address", "body", "type"},
                "date >= ?",
                new String[]{String.valueOf(startedAt - 60_000L)},
                "date DESC")) {
            if (c == null) return -1;
            int best = -1;
            while (c.moveToNext()) {
                String address = c.getString(0) != null ? c.getString(0).replaceAll("[^0-9]", "") : "";
                String body = c.getString(1) != null ? c.getString(1) : "";
                if (!address.endsWith(last10) || !body.trim().equals(message.trim())) continue;
                int type = c.getInt(2);
                if (type == TYPE_SENT) return TYPE_SENT;
                best = type;
            }
            return best;
        } catch (Exception e) {
            Log.w(TAG, "Could not read SMS store: " + e.getMessage());
            return -1;
        }
    }
}
