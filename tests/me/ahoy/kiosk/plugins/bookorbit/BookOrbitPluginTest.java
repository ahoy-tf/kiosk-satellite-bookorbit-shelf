// SPDX-License-Identifier: Apache-2.0
package me.ahoy.kiosk.plugins.bookorbit;

import java.nio.file.Files;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import me.jxl.kiosk.plugins.OverlayFactory;
import me.jxl.kiosk.plugins.PluginHost;

/**
 * Exercises the plugin against the SDK without a device. The offline platform
 * jar only offers stub Android and org.json classes, so the tests cover the
 * settings, time-frame and lifecycle paths that run as plain Java.
 */
public final class BookOrbitPluginTest {
    static final class Host implements PluginHost {
        final java.util.List<String> screensavers = new java.util.ArrayList<>();
        String status;
        boolean statusIsError;
        final String data;

        Host() throws Exception {
            data = Files.createTempDirectory("bookorbit-test").toFile().getAbsolutePath();
        }

        @Override public void publishScreensaverView(String key, String title, OverlayFactory factory) {
            screensavers.add(key);
        }

        @Override public String dataDirectory() { return data; }
        @Override public void showWindow(String title, String message, String buttonLabel) {}
        @Override public void hideWindow() {}
        @Override public void status(String message, boolean error) { status = message; statusIsError = error; }
        @Override public void log(String message) {}
    }

    public static void main(String[] args) throws Exception {
        testStartPublishesBothScreensavers();
        testMissingCredentialsStatus();
        testConfigDefaults();
        testConfigClamping();
        testPeriodRules();
        testStatuses();
        testFinishedOn();
        testSecretPlaceholderAndPastes();
        testBadKeyShapeHint();
        System.out.println("BookOrbitPluginTest passed");
    }

    static void testSecretPlaceholderAndPastes() {
        Map<String, Object> settings = with(minimal(), "apiKey", "bok_real");
        assert Library.Config.from(settings).apiKey.equals("bok_real");
        assert Library.Config.from(with(minimal(), "apiKey", "__set__"), "bok_saved").apiKey.equals("bok_saved")
                : "The __set__ placeholder must keep the previously saved key";
        assert Library.Config.from(with(minimal(), "apiKey", "__set__")).apiKey.isEmpty();
        assert Library.Config.from(with(minimal(), "apiKey", " Bearer bok_x ")).apiKey.equals("bok_x");
        assert Library.Config.from(with(minimal(), "apiKey", "\"bok_x\"")).apiKey.equals("bok_x");
        assert Library.Config.from(with(minimal(), "apiKey", "Authorization: Bearer bok_x")).apiKey.equals("bok_x");
    }

    static void testBadKeyShapeHint() throws Exception {
        Host host = new Host();
        BookOrbitPlugin plugin = new BookOrbitPlugin();
        plugin.start(host, with(with(minimal(), "apiKey", "not-a-bookorbit-key"), "serverUrl", "http://books.example.com"));
        assert host.status != null && host.status.contains("bok_") : "Expected a key-shape hint, got: " + host.status;
        assert host.statusIsError : "A wrong-shaped key is an error";
        plugin.stop();
    }

    static void testStartPublishesBothScreensavers() throws Exception {
        Host host = new Host();
        BookOrbitPlugin plugin = new BookOrbitPlugin();
        plugin.start(host, minimal());
        assert host.screensavers.equals(Arrays.asList(BookOrbitPlugin.SLIDESHOW_KEY, BookOrbitPlugin.GRID_KEY))
                : "Expected both screensavers, got " + host.screensavers;
        plugin.stop();
        plugin.stop();
    }

    static void testMissingCredentialsStatus() throws Exception {
        Host host = new Host();
        BookOrbitPlugin plugin = new BookOrbitPlugin();
        plugin.start(host, minimal());
        assert host.status != null && host.status.contains("API key") : "Expected a setup hint, got: " + host.status;
        assert !host.statusIsError : "A missing key is a hint, not an error";
        plugin.execute("refresh", Collections.emptyMap());
        plugin.configure(minimal());
        plugin.stop();
    }

    static void testConfigDefaults() {
        Library.Config config = Library.Config.from(minimal());
        assert config.serverUrl.isEmpty();
        assert config.period.equals(BookOrbitPlugin.PERIOD_CALENDAR_YEAR);
        assert config.maxBooks == 100 && config.slideSeconds == 8 && config.gridMax == 24;
        assert config.showInfo && config.showDate && config.crop;
        assert !config.shuffle && !config.statuses.contains("abandoned");
        assert !config.sameQuery(Library.Config.from(with(minimal(), "period", BookOrbitPlugin.PERIOD_LAST_12)));
        assert config.sameQuery(Library.Config.from(with(minimal(), "slideSeconds", 30))) : "A slide length change alone must not refetch";
    }

    static void testConfigClamping() {
        Map<String, Object> settings = minimal();
        settings.put("serverUrl", " https://books.example.com/ ");
        settings.put("maxBooks", 9999);
        settings.put("slideSeconds", 1);
        settings.put("gridMax", 0);
        Library.Config config = Library.Config.from(settings);
        assert config.serverUrl.equals("https://books.example.com") : config.serverUrl;
        assert config.maxBooks == 500 && config.slideSeconds == 3 && config.gridMax == 4;
        Map<String, Object> junk = with(minimal(), "maxBooks", "many");
        assert Library.Config.from(junk).maxBooks == 100;
    }

    static void testPeriodRules() {
        Map<String, Object> settings = with(minimal(), "period", BookOrbitPlugin.PERIOD_LAST_12);
        Map<String, Object> rule = rule(settings);
        assert "withinLast".equals(rule.get("operator")) && Integer.valueOf(365).equals(rule.get("value")) : rule;
        settings.put("period", BookOrbitPlugin.PERIOD_LAST_90);
        assert Integer.valueOf(90).equals(rule(settings).get("value"));
        settings.put("period", BookOrbitPlugin.PERIOD_ALL);
        assert rule(settings) == null;
        settings.put("period", BookOrbitPlugin.PERIOD_CALENDAR_YEAR);
        Map<String, Object> year = rule(settings);
        assert "between".equals(year.get("operator")) : year;
        Calendar thisYear = Calendar.getInstance();
        String yearNumber = String.valueOf(thisYear.get(Calendar.YEAR));
        assert year.get("value").equals(yearNumber + "-01-01") : year;
        assert year.get("valueTo").equals(yearNumber + "-12-31") : year;
        settings.put("period", BookOrbitPlugin.PERIOD_CUSTOM);
        settings.put("customStart", "2025-01-02");
        settings.put("customEnd", "2025-06-30");
        Map<String, Object> custom = rule(settings);
        assert "2025-01-02".equals(custom.get("value")) && "2025-06-30".equals(custom.get("valueTo")) : custom;
        settings.remove("customEnd");
        assert Dates.isoToday().equals(rule(settings).get("valueTo"));
        assert !Dates.customRangeValid("2025-06-30", "2025-01-02") : "End before start is invalid";
        assert !Dates.customRangeValid("not-a-date", "") : "Unparseable dates are invalid";
        assert Dates.customRangeValid("2025-01-02", "") : "Start only is valid";
    }

    static Map<String, Object> rule(Map<String, Object> settings) {
        Library.Config config = Library.Config.from(settings);
        return Dates.finishedRule(config.period, config.customStart, config.customEnd);
    }

    static void testStatuses() {
        assert Library.Config.from(minimal()).statuses.equals(Arrays.asList("read", "skimmed"));
        Map<String, Object> withAbandoned = with(minimal(), "includeAbandoned", true);
        assert Library.Config.from(withAbandoned).statuses.equals(Arrays.asList("read", "skimmed", "abandoned"));
    }

    static void testFinishedOn() {
        assert "March 12, 2026".equals(Dates.finishedOn("2026-03-12", Locale.US));
        assert "".equals(Dates.finishedOn(null, Locale.US));
        assert "".equals(Dates.finishedOn("2026-13-40", Locale.US));
        assert "".equals(Dates.finishedOn("yesterday", Locale.US));
        assert Dates.isDate("2025-12-31") && !Dates.isDate("2025-2-3");
    }

    static Map<String, Object> minimal() {
        return new HashMap<>();
    }

    static Map<String, Object> with(Map<String, Object> settings, String key, Object value) {
        Map<String, Object> copy = new HashMap<>(settings);
        copy.put(key, value);
        return copy;
    }
}
