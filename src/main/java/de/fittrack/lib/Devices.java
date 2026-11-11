package de.fittrack.lib;

/** Kurze Gerätebeschreibung aus dem User-Agent für die Übersicht „Angemeldete Geräte“ (z. B. "Chrome · macOS"). */
public final class Devices {

    private Devices() {
    }

    public static String describe(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) return "Unbekanntes Gerät";
        String ua = userAgent;
        String browser;
        if (ua.contains("Edg/")) browser = "Edge";
        else if (ua.contains("OPR/") || ua.contains("Opera")) browser = "Opera";
        else if (ua.contains("Firefox/")) browser = "Firefox";
        else if (ua.contains("Chrome/") || ua.contains("CriOS/")) browser = "Chrome";
        else if (ua.contains("Safari/")) browser = "Safari";
        else if (ua.startsWith("curl/")) browser = "curl";
        else if (ua.contains("Java-http-client")) browser = "Java-Client";
        else browser = "Browser";

        String os = null;
        if (ua.contains("iPhone")) os = "iPhone";
        else if (ua.contains("iPad")) os = "iPad";
        else if (ua.contains("Android")) os = "Android";
        else if (ua.contains("Mac OS X") || ua.contains("Macintosh")) os = "macOS";
        else if (ua.contains("Windows")) os = "Windows";
        else if (ua.contains("CrOS")) os = "ChromeOS";
        else if (ua.contains("Linux")) os = "Linux";

        String result = os == null ? browser : browser + " · " + os;
        return result.length() > 60 ? result.substring(0, 60) : result;
    }
}
