package net.bruestel.ohpanel.settings

/**
 * The POSIX rule of each timezone the ESP32's page offers (esp32/www/index.html TZ_GROUPS): the ESP32's C library knows no
 * names, so its clock settings carry both ("tz_name", "tz_posix") -- a backup of the NSPanel Pro gives the rule too,
 * so the ESP32 can take it. Android itself takes the name alone.
 */
object TzPosix {
    val RULES: Map<String, String> = mapOf(
        "Europe/Berlin" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/Vienna" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/Zurich" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/Amsterdam" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/Brussels" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/Paris" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/Rome" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/Madrid" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/Copenhagen" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/Oslo" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/Stockholm" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/Warsaw" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/Prague" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/Budapest" to "CET-1CEST,M3.5.0,M10.5.0/3",
        "Europe/London" to "GMT0BST,M3.5.0/1,M10.5.0",
        "Europe/Dublin" to "GMT0IST,M3.5.0/1,M10.5.0",
        "Europe/Lisbon" to "WET0WEST,M3.5.0/1,M10.5.0",
        "Europe/Helsinki" to "EET-2EEST,M3.5.0/3,M10.5.0/4",
        "Europe/Athens" to "EET-2EEST,M3.5.0/3,M10.5.0/4",
        "Europe/Bucharest" to "EET-2EEST,M3.5.0/3,M10.5.0/4",
        "Europe/Kyiv" to "EET-2EEST,M3.5.0/3,M10.5.0/4",
        "Europe/Istanbul" to "<+03>-3",
        "Europe/Moscow" to "MSK-3",
        "America/New_York" to "EST5EDT,M3.2.0,M11.1.0",
        "America/Chicago" to "CST6CDT,M3.2.0,M11.1.0",
        "America/Denver" to "MST7MDT,M3.2.0,M11.1.0",
        "America/Phoenix" to "MST7",
        "America/Los_Angeles" to "PST8PDT,M3.2.0,M11.1.0",
        "America/Anchorage" to "AKST9AKDT,M3.2.0,M11.1.0",
        "Pacific/Honolulu" to "HST10",
        "America/Sao_Paulo" to "<-03>3",
        "Africa/Johannesburg" to "SAST-2",
        "Asia/Dubai" to "<+04>-4",
        "Asia/Kolkata" to "IST-5:30",
        "Asia/Bangkok" to "<+07>-7",
        "Asia/Shanghai" to "CST-8",
        "Asia/Singapore" to "<+08>-8",
        "Asia/Tokyo" to "JST-9",
        "Australia/Perth" to "AWST-8",
        "Australia/Sydney" to "AEST-10AEDT,M10.1.0,M4.1.0/3",
        "Pacific/Auckland" to "NZST-12NZDT,M9.5.0,M4.1.0/3",
        "UTC" to "UTC0",
    )
}
