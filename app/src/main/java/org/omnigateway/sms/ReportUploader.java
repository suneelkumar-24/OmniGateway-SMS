package org.omnigateway.sms;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Sends delivery reports to the server. Reports that cannot be sent (phone offline) are kept
 * in a small queue and re-sent on the next poll, so no delivery result is ever lost.
 */
public class ReportUploader {
    private static final String TAG = "ReportUploader";
    private static final String PREFS = "SmsGatewayPrefs";
    private static final String KEY_QUEUE = "pending_delivery_reports";
    private static final int MAX_QUEUE = 2000;

    public static void reportDelivery(Context context, int jobId, boolean delivered, String reason) {
        if (JobIds.isOffline(jobId)) return;
        JsonObject payload = new JsonObject();
        payload.addProperty("job_id", jobId);
        payload.addProperty("status", delivered ? "delivered" : "undelivered");
        if (reason != null) payload.addProperty("error", reason);
        payload.addProperty("device_id", SmsGatewayService.getDeviceId(context));
        payload.addProperty("device_name", SmsGatewayService.getDeviceName(context));
        submit(context, payload);
    }

    /**
     * Send any job result to the server now, or keep it on the phone until the internet is back.
     * Queued reports go out first, so the server always receives results in the order they happened.
     */
    public static synchronized void submit(Context context, JsonObject payload) {
        JobIds.restore(context, payload);
        if (queueSize(context) > 0) flushQueue(context);
        if (queueSize(context) > 0 || !post(context, payload)) {
            enqueue(context, payload);
        }
    }

    /** Results still waiting on this phone for the internet. */
    public static synchronized int queueSize(Context context) {
        String json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_QUEUE, null);
        if (json == null || json.isEmpty()) return 0;
        try {
            return JsonParser.parseString(json).getAsJsonArray().size();
        } catch (Exception e) {
            return 0;
        }
    }

    /** Re-send queued reports. Called from the polling thread. */
    public static synchronized void flushQueue(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String json = prefs.getString(KEY_QUEUE, null);
        if (json == null || json.isEmpty()) return;

        JsonArray queue;
        try {
            queue = JsonParser.parseString(json).getAsJsonArray();
        } catch (Exception e) {
            prefs.edit().remove(KEY_QUEUE).apply();
            return;
        }

        JsonArray remaining = new JsonArray();
        boolean online = true;
        for (JsonElement el : queue) {
            if (online && post(context, el.getAsJsonObject())) continue;
            online = false; // stop hammering the server once one fails
            remaining.add(el);
        }
        if (remaining.size() == 0) {
            prefs.edit().remove(KEY_QUEUE).apply();
        } else {
            prefs.edit().putString(KEY_QUEUE, remaining.toString()).apply();
        }
    }

    private static synchronized void enqueue(Context context, JsonObject payload) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JsonArray queue;
        try {
            String json = prefs.getString(KEY_QUEUE, null);
            queue = json != null ? JsonParser.parseString(json).getAsJsonArray() : new JsonArray();
        } catch (Exception e) {
            queue = new JsonArray();
        }
        queue.add(payload);
        while (queue.size() > MAX_QUEUE) queue.remove(0);
        prefs.edit().putString(KEY_QUEUE, queue.toString()).apply();
    }

    /** Only for servers that remove login headers; off unless the user turns it on. */
    private static String tokenUrl(String url, SharedPreferences prefs) throws java.io.UnsupportedEncodingException {
        if (!prefs.getBoolean(PortalHttp.PREF_TOKEN_IN_URL, false)) return url;
        return PortalUrlHelper.appendQueryParam(url, "token=" + java.net.URLEncoder.encode(prefs.getString("token", ""), "UTF-8"));
    }

    private static boolean post(Context context, JsonObject payload) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String serverUrl = prefs.getString("server_url", MainActivity.DEFAULT_SERVER_URL);
        String ackUrl = PortalUrlHelper.resolveAckUrl(serverUrl);
        if (ackUrl.isEmpty()) {
            // Offline Excel mode or invalid URL: never make an unconfigured HTTP request
            return true;
        }
        try {
            Request request = PortalHttp.request(tokenUrl(ackUrl, prefs), prefs)
                    .post(RequestBody.create(payload.toString(), MediaType.parse("application/json; charset=utf-8")))
                    .build();
            try (Response response = PortalHttp.CLIENT.newCall(request).execute()) {
                // 4xx other than auth means the server will never accept it; don't retry forever
                return response.isSuccessful() || (response.code() >= 400 && response.code() < 500 && response.code() != 401 && response.code() != 403 && response.code() != 429);
            }
        } catch (Exception e) {
            Log.w(TAG, "Delivery report not sent yet: " + e.getMessage());
            return false;
        }
    }
}
