package com.phlox.server;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A browser hint, not a verified device name. No raw user-agent is retained. */
public final class DeviceIdentity {
    private static final Pattern ANDROID_MODEL = Pattern.compile("Android\\s+[^;)]{1,20};\\s*([^;)]{2,70})", Pattern.CASE_INSENSITIVE);
    private DeviceIdentity() {}

    public static String fromUserAgent(String ua) {
        if (ua == null || ua.isEmpty()) return "";
        if (ua.length() > 512) ua = ua.substring(0, 512);
        String lower = ua.toLowerCase(Locale.ROOT);
        if (lower.contains("android")) {
            Matcher matcher = ANDROID_MODEL.matcher(ua);
            if (matcher.find()) {
                String value = matcher.group(1).split("(?i)\\s+Build/")[0].trim();
                if (value.matches("[A-Za-z0-9][A-Za-z0-9 ._+\\-]{1,59}") &&
                        !value.equalsIgnoreCase("K") && !value.equalsIgnoreCase("wv") &&
                        !value.matches("(?i)[a-z]{2}[-_][a-z]{2}") && !value.equalsIgnoreCase("Linux")) {
                    return value + " (Android model)";
                }
            }
            return lower.contains("mobile") ? "Android phone" : "Android device";
        }
        if (lower.contains("iphone")) return "iPhone";
        if (lower.contains("ipad")) return "iPad";
        if (lower.contains("windows")) return "Windows PC";
        if (lower.contains("macintosh") || lower.contains("mac os")) return "Mac";
        if (lower.contains("cros")) return "Chromebook";
        if (lower.contains("linux")) return "Linux device";
        return "";
    }
}
