package org.omnigateway.sms;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

/**
 * Universal User-Configurable Rate Limiting & Anti-Spam Shield.
 * Empowers the user to configure BOTH dynamic time windows (minutes/hours)
 * AND custom safe SMS counts according to their telecom carrier regulations.
 */
public class RateLimitManager {

    private static final String PREF_NAME = "SmsGatewayPrefs";
    private static final String KEY_TIMESTAMPS = "rate_limit_timestamps";

    // Careful starting values, not legal limits. Users set these to match their own country and SIM plan.
    public static final int DEFAULT_W1_MINS = 15;
    public static final int DEFAULT_W1_LIMIT = 30;

    public static final int DEFAULT_W2_HOURS = 1;
    public static final int DEFAULT_W2_LIMIT = 100;

    public static final int DEFAULT_W3_HOURS = 24;
    public static final int DEFAULT_W3_LIMIT = 400;

    // Backward compatibility aliases
    public static final int DEFAULT_LIMIT_15M = DEFAULT_W1_LIMIT;
    public static final int DEFAULT_LIMIT_1H = DEFAULT_W2_LIMIT;
    public static final int DEFAULT_LIMIT_24H = DEFAULT_W3_LIMIT;

    public static final int DEFAULT_DELAY = 8;
    public static final boolean DEFAULT_JITTER = true;
    public static final int DEFAULT_COOLDOWN_MINUTES = 3;

    private static final Object LOCK = new Object();
    private static List<Long> sentTimestampsCache = null;
    private static final Random random = new Random();

    public static class LimitResult {
        public final boolean allowed;
        public final String reason;
        public final int waitSeconds;
        public final int countW1;
        public final int countW2;
        public final int countW3;
        public final int w1Mins;
        public final int w2Hours;
        public final int w3Hours;
        public final int w1Limit;
        public final int w2Limit;
        public final int w3Limit;

        public LimitResult(boolean allowed, String reason, int waitSeconds,
                           int countW1, int countW2, int countW3,
                           int w1Mins, int w2Hours, int w3Hours,
                           int w1Limit, int w2Limit, int w3Limit) {
            this.allowed = allowed;
            this.reason = reason;
            this.waitSeconds = waitSeconds;
            this.countW1 = countW1;
            this.countW2 = countW2;
            this.countW3 = countW3;
            this.w1Mins = w1Mins;
            this.w2Hours = w2Hours;
            this.w3Hours = w3Hours;
            this.w1Limit = w1Limit;
            this.w2Limit = w2Limit;
            this.w3Limit = w3Limit;
        }

        // Backward compatibility getters
        public int getSent15m() { return countW1; }
        public int getSent1h() { return countW2; }
        public int getSent24h() { return countW3; }
    }

    /**
     * Check if a message can be safely dispatched right now under user-configured dynamic windows and limits.
     */
    public static LimitResult canSendNow(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);


        // Dynamic Window 1 (Minutes): e.g. 15 mins -> 30 SMS
        int w1Mins = Math.max(1, prefs.getInt("window1_mins", DEFAULT_W1_MINS));
        int w1Limit = prefs.getInt("window1_limit", prefs.getInt("limit_15m", DEFAULT_W1_LIMIT));

        // Dynamic Window 2 (Hours): e.g. 1 hour -> 100 SMS
        int w2Hours = Math.max(1, prefs.getInt("window2_hours", DEFAULT_W2_HOURS));
        int w2Limit = prefs.getInt("window2_limit", prefs.getInt("limit_1h", DEFAULT_W2_LIMIT));

        // Dynamic Window 3 (Hours): e.g. 24 hours -> 400 SMS
        int w3Hours = Math.max(1, prefs.getInt("window3_hours", DEFAULT_W3_HOURS));
        int w3Limit = prefs.getInt("window3_limit", prefs.getInt("limit_24h", DEFAULT_W3_LIMIT));

        int cooldownMins = Math.max(1, prefs.getInt("cooldown_minutes", DEFAULT_COOLDOWN_MINUTES));

        long now = System.currentTimeMillis();
        long window1Ms = now - (w1Mins * 60L * 1000L);
        long window2Ms = now - (w2Hours * 60L * 60L * 1000L);
        long window3Ms = now - (w3Hours * 60L * 60L * 1000L);

        List<Long> timestamps = getTimestamps(context, now, Math.max(48, w3Hours));

        int countW1 = 0;
        int countW2 = 0;
        int countW3 = 0;

        for (Long ts : timestamps) {
            if (ts >= window1Ms) countW1++;
            if (ts >= window2Ms) countW2++;
            if (ts >= window3Ms) countW3++;
        }

        // 1. Check Window 3 limit (Long Window / Daily)
        if (w3Limit > 0 && countW3 >= w3Limit) {
            return new LimitResult(
                    false,
                    w3Hours + "-Hour Limit Reached (" + countW3 + "/" + w3Limit + " SMS in " + w3Hours + "h). Queue held to protect SIM.",
                    Math.max(60, cooldownMins * 60),
                    countW1, countW2, countW3, w1Mins, w2Hours, w3Hours, w1Limit, w2Limit, w3Limit
            );
        }

        // 2. Check Window 2 limit (Medium Window / Hourly)
        if (w2Limit > 0 && countW2 >= w2Limit) {
            return new LimitResult(
                    false,
                    w2Hours + "-Hour Limit Reached (" + countW2 + "/" + w2Limit + " SMS in " + w2Hours + "h). Cooling down for " + cooldownMins + " mins.",
                    Math.max(60, cooldownMins * 60),
                    countW1, countW2, countW3, w1Mins, w2Hours, w3Hours, w1Limit, w2Limit, w3Limit
            );
        }

        // 3. Check Window 1 limit (Short Window / Minutes)
        if (w1Limit > 0 && countW1 >= w1Limit) {
            return new LimitResult(
                    false,
                    w1Mins + "-Minute Frequency Limit Reached (" + countW1 + "/" + w1Limit + " SMS in " + w1Mins + "m). Cooling down for " + cooldownMins + " mins.",
                    Math.max(30, cooldownMins * 60),
                    countW1, countW2, countW3, w1Mins, w2Hours, w3Hours, w1Limit, w2Limit, w3Limit
            );
        }

        return new LimitResult(true, "Safe to send", 0, countW1, countW2, countW3,
                w1Mins, w2Hours, w3Hours, w1Limit, w2Limit, w3Limit);
    }

    /**
     * Record a sent message timestamp for telemetry and rate control.
     */
    public static void recordSent(Context context) {
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            List<Long> timestamps = getTimestamps(context, now, 48);
            timestamps.add(now);
            saveTimestamps(context, timestamps);
        }
    }

    /**
     * Calculates safe delay in seconds with optional human jitter.
     */
    public static int getCalculatedDelaySeconds(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        int baseDelay = prefs.getInt("delay_seconds", DEFAULT_DELAY);
        boolean jitterEnabled = prefs.getBoolean("enable_jitter", DEFAULT_JITTER);

        if (!jitterEnabled) {
            return Math.max(2, baseDelay);
        }

        // Add human jitter between -1 and +2 seconds
        int jitter = random.nextInt(4) - 1; // -1, 0, 1, 2
        return Math.max(3, baseDelay + jitter);
    }

    public static class TelemetrySnapshot {
        public final int w1Mins;
        public final int w1Limit;
        public final int countW1;

        public final int w2Hours;
        public final int w2Limit;
        public final int countW2;

        public final int w3Hours;
        public final int w3Limit;
        public final int countW3;

        public TelemetrySnapshot(int w1Mins, int w1Limit, int countW1,
                                 int w2Hours, int w2Limit, int countW2,
                                 int w3Hours, int w3Limit, int countW3) {
            this.w1Mins = w1Mins;
            this.w1Limit = w1Limit;
            this.countW1 = countW1;
            this.w2Hours = w2Hours;
            this.w2Limit = w2Limit;
            this.countW2 = countW2;
            this.w3Hours = w3Hours;
            this.w3Limit = w3Limit;
            this.countW3 = countW3;
        }

        @Override
        public String toString() {
            return w1Mins + "m: " + countW1 + "/" + w1Limit + " | " +
                   w2Hours + "h: " + countW2 + "/" + w2Limit + " | " +
                   w3Hours + "h: " + countW3 + "/" + w3Limit;
        }
    }

    /**
     * Get snapshot of sent counters for UI telemetry display.
     */
    public static TelemetrySnapshot getDynamicTelemetry(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);

        int w1Mins = Math.max(1, prefs.getInt("window1_mins", DEFAULT_W1_MINS));
        int w1Limit = prefs.getInt("window1_limit", prefs.getInt("limit_15m", DEFAULT_W1_LIMIT));

        int w2Hours = Math.max(1, prefs.getInt("window2_hours", DEFAULT_W2_HOURS));
        int w2Limit = prefs.getInt("window2_limit", prefs.getInt("limit_1h", DEFAULT_W2_LIMIT));

        int w3Hours = Math.max(1, prefs.getInt("window3_hours", DEFAULT_W3_HOURS));
        int w3Limit = prefs.getInt("window3_limit", prefs.getInt("limit_24h", DEFAULT_W3_LIMIT));

        long now = System.currentTimeMillis();
        long window1Ms = now - (w1Mins * 60L * 1000L);
        long window2Ms = now - (w2Hours * 60L * 60L * 1000L);
        long window3Ms = now - (w3Hours * 60L * 60L * 1000L);

        List<Long> timestamps = getTimestamps(context, now, Math.max(48, w3Hours));
        int countW1 = 0, countW2 = 0, countW3 = 0;

        for (Long ts : timestamps) {
            if (ts >= window1Ms) countW1++;
            if (ts >= window2Ms) countW2++;
            if (ts >= window3Ms) countW3++;
        }

        return new TelemetrySnapshot(w1Mins, w1Limit, countW1, w2Hours, w2Limit, countW2, w3Hours, w3Limit, countW3);
    }

    /**
     * Legacy helper method returning int[]{countW1, countW2, countW3}.
     */
    public static int[] getTelemetry(Context context) {
        TelemetrySnapshot s = getDynamicTelemetry(context);
        return new int[]{s.countW1, s.countW2, s.countW3};
    }

    private static List<Long> getTimestamps(Context context, long now, int maxHoursToKeep) {
        synchronized (LOCK) {
            if (sentTimestampsCache == null) {
                SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
                String json = prefs.getString(KEY_TIMESTAMPS, null);
                if (json != null) {
                    try {
                        Type type = new TypeToken<ArrayList<Long>>() {}.getType();
                        sentTimestampsCache = new Gson().fromJson(json, type);
                    } catch (Exception ignored) {
                        sentTimestampsCache = new ArrayList<>();
                    }
                } else {
                    sentTimestampsCache = new ArrayList<>();
                }
            }

            // Prune timestamps older than maxHoursToKeep hours
            long cutoff = now - (maxHoursToKeep * 60L * 60L * 1000L);
            Iterator<Long> it = sentTimestampsCache.iterator();
            boolean pruned = false;
            while (it.hasNext()) {
                if (it.next() < cutoff) {
                    it.remove();
                    pruned = true;
                }
            }
            if (pruned) {
                saveTimestamps(context, sentTimestampsCache);
            }

            return sentTimestampsCache;
        }
    }

    private static void saveTimestamps(Context context, List<Long> list) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            String json = new Gson().toJson(list);
            prefs.edit().putString(KEY_TIMESTAMPS, json).apply();
        } catch (Exception ignored) {}
    }
}
