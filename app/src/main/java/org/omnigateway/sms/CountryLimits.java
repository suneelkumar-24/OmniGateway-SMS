package org.omnigateway.sms;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Starting SMS limits per country, from assets/country_limits.json. The user can change every number. */
public class CountryLimits {
    final int per15Minutes;
    final int perHour;
    final int perDay;
    /** True when the file has an entry for this country, false when the general one is used. */
    final boolean specific;

    private CountryLimits(JsonObject json, boolean specific) {
        per15Minutes = json.get("per_15_minutes").getAsInt();
        perHour = json.get("per_hour").getAsInt();
        perDay = json.get("per_day").getAsInt();
        this.specific = specific;
    }

    static CountryLimits forCountry(Context context, String iso) {
        try (InputStreamReader reader = new InputStreamReader(
                context.getAssets().open("country_limits.json"), StandardCharsets.UTF_8)) {
            JsonObject all = JsonParser.parseReader(reader).getAsJsonObject();
            boolean known = iso != null && iso.length() == 2 && all.has(iso);
            return new CountryLimits(all.getAsJsonObject(known ? iso : "default"), known);
        } catch (Exception e) {
            throw new IllegalStateException("country_limits.json is missing or broken", e);
        }
    }

    /** On first start, fill in the limits for the country found from the SIM. */
    static void applyOnce(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("SmsGatewayPrefs", Context.MODE_PRIVATE);
        if (prefs.contains("window1_limit")) return;
        CountryLimits limits = forCountry(context, PhoneFormat.country(context));
        prefs.edit()
                .putInt("window1_mins", 15).putInt("window1_limit", limits.per15Minutes)
                .putInt("window2_hours", 1).putInt("window2_limit", limits.perHour)
                .putInt("window3_hours", 24).putInt("window3_limit", limits.perDay)
                .apply();
    }
}
