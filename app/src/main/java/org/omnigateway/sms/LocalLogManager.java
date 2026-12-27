package org.omnigateway.sms;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

public class LocalLogManager {

    private static final String PREF_NAME = "SmsGatewayLocalLogs";
    private static final String KEY_LOGS = "dispatched_logs_json";
    private static final int MAX_LOGS = 150;
    private static final Gson gson = new Gson();

    public static synchronized void addLog(Context context, SmsLogItem item) {
        if (context == null || item == null) return;
        List<SmsLogItem> logs = getLogs(context);
        logs.add(0, item); // Prepend to top

        // Limit size to avoid excessive memory usage
        if (logs.size() > MAX_LOGS) {
            logs = new ArrayList<>(logs.subList(0, MAX_LOGS));
        }

        saveLogsInternal(context, logs);
    }

    public static synchronized void updateDelivery(Context context, int jobId, boolean delivered, String reason) {
        if (context == null) return;
        List<SmsLogItem> logs = getLogs(context);
        for (SmsLogItem item : logs) {
            if (item.jobId == jobId) {
                item.delivery = delivered ? "delivered" : "not_delivered";
                item.deliveryError = delivered ? null : reason;
                saveLogsInternal(context, logs);
                return;
            }
        }
    }

    /** The SIM's answer for an SMS that timed out ("unconfirmed") finally arrived. */
    public static synchronized void resolveSend(Context context, int jobId, boolean sent, String error) {
        if (context == null) return;
        List<SmsLogItem> logs = getLogs(context);
        for (SmsLogItem item : logs) {
            if (item.jobId == jobId) {
                item.success = sent;
                item.error = sent ? null : error;
                if (!"delivered".equals(item.delivery) && !"not_delivered".equals(item.delivery)) {
                    item.delivery = sent ? "awaiting" : null;
                }
                saveLogsInternal(context, logs);
                return;
            }
        }
    }

    public static synchronized List<SmsLogItem> getLogs(Context context) {
        if (context == null) return new ArrayList<>();
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        String json = prefs.getString(KEY_LOGS, null);
        if (json == null || json.trim().isEmpty()) {
            return new ArrayList<>();
        }

        try {
            Type listType = new TypeToken<ArrayList<SmsLogItem>>() {}.getType();
            List<SmsLogItem> items = gson.fromJson(json, listType);
            return items != null ? items : new ArrayList<>();
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    public static synchronized void clearLogs(Context context) {
        if (context == null) return;
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        prefs.edit().remove(KEY_LOGS).apply();
    }

    private static void saveLogsInternal(Context context, List<SmsLogItem> logs) {
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        String json = gson.toJson(logs);
        prefs.edit().putString(KEY_LOGS, json).apply();
    }
}
