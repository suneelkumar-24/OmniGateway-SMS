package org.omnigateway.sms;

import android.content.Context;
import android.telephony.PhoneNumberUtils;
import android.telephony.TelephonyManager;

import java.util.Locale;

/**
 * Turns local numbers into international ones (+country code) for any country, using the
 * numbering rules built into Android. Numbers it does not recognise, such as short codes,
 * are sent exactly as given.
 */
public class PhoneFormat {
    static final String PREF_COUNTRY = "country_iso";

    /** The country chosen in Settings, else the SIM's country, else the phone's region. */
    public static String country(Context context) {
        String saved = context.getSharedPreferences("SmsGatewayPrefs", Context.MODE_PRIVATE).getString(PREF_COUNTRY, "");
        if (saved != null && saved.length() == 2) return saved.toUpperCase(Locale.ROOT);
        return detected(context);
    }

    static String detected(Context context) {
        TelephonyManager tm = (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
        if (tm != null) {
            String sim = tm.getSimCountryIso();
            if (sim != null && sim.length() == 2) return sim.toUpperCase(Locale.ROOT);
        }
        return Locale.getDefault().getCountry().toUpperCase(Locale.ROOT);
    }

    public static String forSending(Context context, String raw) {
        return forSending(raw, country(context));
    }

    static String forSending(String raw, String countryIso) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        String digits = trimmed.replaceAll("[^0-9]", "");
        String clean = trimmed.startsWith("+") ? "+" + digits : digits;
        if (digits.isEmpty()) return "";
        String e164 = PhoneNumberUtils.formatNumberToE164(clean, countryIso);
        return e164 != null ? e164 : clean;
    }
}
