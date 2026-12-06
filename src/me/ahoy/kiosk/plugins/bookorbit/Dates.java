// SPDX-License-Identifier: Apache-2.0
// SPDX-License-Identifier: Apache-2.0
package me.ahoy.kiosk.plugins.bookorbit;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Shared date helpers. BookOrbit sends finish dates as YYYY-MM-DD, and java.time needs API 26, so
 * everything runs through Calendar and SimpleDateFormat.
 */
final class Dates {
    private static final String ISO = "yyyy-MM-dd";
    /** Safe lower bound for custom ranges that only set an end date. */
    private static final String FLOOR = "1970-01-01";

    private Dates() {}

    /** Parses YYYY-MM-DD, or null when the value is not a whole date. */
    static Calendar parse(String value) {
        if (value == null || value.length() != 10) return null;
        SimpleDateFormat format = new SimpleDateFormat(ISO, Locale.US);
        format.setLenient(false);
        try {
            Calendar day = Calendar.getInstance();
            day.setTime(format.parse(value));
            return day;
        } catch (java.text.ParseException error) {
            return null;
        }
    }

    static String iso(Calendar day) {
        return new SimpleDateFormat(ISO, Locale.US).format(day.getTime());
    }

    static String isoToday() {
        return iso(Calendar.getInstance());
    }

    /** "March 12, 2026" in the device locale, or "" when there is no date. */
    static String finishedOn(String isoDate, Locale locale) {
        Calendar day = parse(isoDate);
        if (day == null) return "";
        return new SimpleDateFormat("MMMM d, yyyy", locale).format(day.getTime());
    }

    /**
     * The finishedAt filter rule for the chosen time frame, as a JSON-compatible map the request
     * builder turns into JSON. Null when the period has no date bound.
     */
    static Map<String, Object> finishedRule(String period, String customStart, String customEnd) {
        if (BookOrbitPlugin.PERIOD_LAST_12.equals(period)) return between("withinLast", 365, null);
        if (BookOrbitPlugin.PERIOD_LAST_90.equals(period)) return between("withinLast", 90, null);
        if (BookOrbitPlugin.PERIOD_CALENDAR_YEAR.equals(period)) {
            Calendar year = Calendar.getInstance();
            year.set(Calendar.MONTH, Calendar.JANUARY);
            year.set(Calendar.DAY_OF_MONTH, 1);
            String from = iso(year);
            year.set(Calendar.MONTH, Calendar.DECEMBER);
            year.set(Calendar.DAY_OF_MONTH, 31);
            return between("between", from, iso(year));
        }
        if (BookOrbitPlugin.PERIOD_CUSTOM.equals(period)) {
            Calendar start = parse(customStart);
            Calendar end = parse(customEnd);
            String from = start != null ? iso(start) : FLOOR;
            String to = end != null ? iso(end) : isoToday();
            return between("between", from, to);
        }
        return null;
    }

    private static Map<String, Object> between(String operator, Object value, Object valueTo) {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("type", "rule");
        rule.put("field", "finishedAt");
        rule.put("operator", operator);
        rule.put("value", value);
        if (valueTo != null) rule.put("valueTo", valueTo);
        return rule;
    }

    /** True when a custom range names dates that make sense, for a friendly status line. */
    static boolean customRangeValid(String customStart, String customEnd) {
        Calendar start = parse(customStart);
        Calendar end = parse(customEnd);
        if (start == null && end == null) return false;
        if (start != null && end != null && start.after(end)) return false;
        return true;
    }

    static boolean isDate(String value) {
        return parse(value) != null;
    }
}
