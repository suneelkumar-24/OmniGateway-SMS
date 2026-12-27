package org.omnigateway.sms;

import java.net.URI;
import java.util.Locale;

/**
 * Strict exact-URL helper.
 * The app NEVER appends hidden paths or connects to any hardcoded URL.
 * Both GET polling and POST delivery acknowledgements use ONLY the exact
 * http:// or https:// URL configured by the user.
 */
public class PortalUrlHelper {

    public static boolean isValidHttpUrl(String rawUrl) {
        if (rawUrl == null) return false;
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty() || "none".equalsIgnoreCase(trimmed)) return false;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return false;
        }
        try {
            URI uri = URI.create(trimmed);
            String host = uri.getHost();
            return host != null && !host.trim().isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    /** Returns the user's exact configured URL if valid, otherwise empty string. Never rewrites the path. */
    public static String resolvePollUrl(String rawUrl) {
        if (!isValidHttpUrl(rawUrl)) return "";
        return rawUrl.trim();
    }

    /** Returns the exact same user-configured URL for POST delivery acknowledgements. Never hits an unconfigured path. */
    public static String resolveAckUrl(String rawUrl) {
        return resolvePollUrl(rawUrl);
    }

    public static String appendQueryParam(String baseUrl, String query) {
        if (baseUrl == null || baseUrl.isEmpty()) return "";
        if (query == null || query.isEmpty()) return baseUrl;
        String q = query.startsWith("?") || query.startsWith("&") ? query.substring(1) : query;
        return baseUrl + (baseUrl.contains("?") ? "&" : "?") + q;
    }
}
