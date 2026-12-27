package org.omnigateway.sms;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Android needs a small whole number per SMS, but servers also use UUIDs or very large numbers as
 * IDs. This remembers which server ID each local number stands for, so reports carry the original.
 */
public class JobIds {
    private static final int MAX_ENTRIES = 5000;
    // Number ranges: below 1 billion = the server's own ID, 1-2 billion = stands for a longer server
    // ID, from 2 billion = sent from this phone (Excel or test), which the server knows nothing about
    private static final int MAPPED = 1_000_000_000;
    private static final int OFFLINE = 2_000_000_000;

    static int newOfflineId() {
        return OFFLINE + (int) (System.currentTimeMillis() % 100_000_000);
    }

    static boolean isOffline(int jobId) {
        return jobId >= OFFLINE;
    }

    private static SharedPreferences store(Context context) {
        return context.getSharedPreferences("SmsGatewayJobIds", Context.MODE_PRIVATE);
    }

    static synchronized int toLocal(Context context, JsonElement serverId) {
        String raw = serverId.toString();
        if (raw.matches("[0-9]{1,9}")) return Integer.parseInt(raw);
        SharedPreferences prefs = store(context);
        if (prefs.getAll().size() >= MAX_ENTRIES) prefs.edit().clear().commit();
        int local = MAPPED + Math.floorMod(raw.hashCode(), MAPPED);
        while (prefs.contains(String.valueOf(local)) && !raw.equals(prefs.getString(String.valueOf(local), null))) {
            local = MAPPED + (local - MAPPED + 1) % MAPPED;
        }
        prefs.edit().putString(String.valueOf(local), raw).commit();
        return local;
    }

    /** Put the server's own ID back into a report before it is sent. */
    static synchronized void restore(Context context, JsonObject payload) {
        if (!payload.has("job_id")) return;
        String raw = store(context).getString(payload.get("job_id").getAsString(), null);
        if (raw != null) payload.add("job_id", JsonParser.parseString(raw));
    }
}
