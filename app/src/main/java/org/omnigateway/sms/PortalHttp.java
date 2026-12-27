package org.omnigateway.sms;

import android.content.SharedPreferences;

import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;

/** The one place that decides how the app talks to, and logs in to, the user's server. */
public class PortalHttp {
    static final String PREF_AUTH = "auth_type";
    static final String PREF_TOKEN_IN_URL = "token_in_url";

    static final String AUTH_GATEWAY = "gateway";
    static final String AUTH_BEARER = "bearer";
    static final String AUTH_API_KEY = "api_key";

    // Redirects are not followed: the token must only ever go to the exact URL the user entered,
    // and a redirected POST would silently lose its delivery report.
    static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build();

    static Request.Builder request(String url, String token, String authType) {
        Request.Builder builder = new Request.Builder().url(url).addHeader("Accept", "application/json");
        if (token == null || token.isEmpty()) return builder;
        if (AUTH_BEARER.equals(authType)) return builder.addHeader("Authorization", "Bearer " + token);
        if (AUTH_API_KEY.equals(authType)) return builder.addHeader("X-API-Key", token);
        return builder.addHeader("X-Gateway-Token", token);
    }

    static Request.Builder request(String url, SharedPreferences prefs) {
        return request(url, prefs.getString("token", ""), prefs.getString(PREF_AUTH, AUTH_GATEWAY));
    }
}
