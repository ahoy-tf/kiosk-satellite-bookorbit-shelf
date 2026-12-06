// SPDX-License-Identifier: Apache-2.0
package me.ahoy.kiosk.plugins.bookorbit;

import java.util.Map;
import me.jxl.kiosk.plugins.KioskPlugin;
import me.jxl.kiosk.plugins.PluginHost;

/**
 * Shows the books you finished in BookOrbit as Kiosk Satellite screensavers: a
 * single-cover slideshow with titles, authors and finished dates, and a shelf
 * of covers. Book data and cover art come from a BookOrbit server through its
 * read-only API key access; the kiosk talks to it directly.
 */
public final class BookOrbitPlugin implements KioskPlugin {
    static final String PERIOD_CALENDAR_YEAR = "This calendar year";
    static final String PERIOD_LAST_12 = "Last 12 months";
    static final String PERIOD_LAST_90 = "Last 90 days";
    static final String PERIOD_ALL = "All time";
    static final String PERIOD_CUSTOM = "Custom range";
    static final String KEY_PREFIX = "bok_";
    static final String[] PERIODS = {
            PERIOD_CALENDAR_YEAR, PERIOD_LAST_12, PERIOD_LAST_90, PERIOD_ALL, PERIOD_CUSTOM,
    };

    static final String SLIDESHOW_KEY = "slideshow";
    static final String GRID_KEY = "grid";

    private final Library library = new Library();
    private PluginHost host;

    @Override
    public synchronized void start(PluginHost host, Map<String, Object> settings) {
        this.host = host;
        library.start(host);
        try {
            host.publishScreensaverView(SLIDESHOW_KEY, "Finished books", new SlideshowScreen(library));
        } catch (UnsupportedOperationException | LinkageError olderHost) {
            host.log("Native screensavers need a newer Kiosk Satellite: " + olderHost);
        }
        try {
            host.publishScreensaverView(GRID_KEY, "Finished books shelf", new GridScreen(library));
        } catch (UnsupportedOperationException | LinkageError olderHost) {
            host.log("Native screensavers need a newer Kiosk Satellite: " + olderHost);
        }
        configure(settings);
    }

    @Override
    public synchronized void configure(Map<String, Object> settings) {
        PluginHost current = host;
        if (current == null) return;
        boolean queryChanged = library.configure(settings);
        Library.Config config = library.config();
        library.covers().setServerUrl(config.serverUrl);
        library.covers().setAuthorization(config.apiKey);
        if (queryChanged) library.refresh();
    }

    @Override
    public synchronized void execute(String command, Map<String, Object> arguments) {
        if ("refresh".equals(command)) library.refresh();
    }

    @Override
    public void onEvent(String event, Map<String, Object> payload) {
        // No subscriptions yet.
    }

    @Override
    public synchronized void stop() {
        library.stop();
        host = null;
    }
}
