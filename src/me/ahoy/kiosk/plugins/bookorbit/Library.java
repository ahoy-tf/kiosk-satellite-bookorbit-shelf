// SPDX-License-Identifier: Apache-2.0
package me.ahoy.kiosk.plugins.bookorbit;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import me.jxl.kiosk.plugins.PluginHost;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The finished books of one BookOrbit reader, for one time frame. Queries
 * {@code POST /api/v1/books/query} with a read-only API key, keeps the newest
 * {@code maxBooks} results and hands cover downloads to {@link CoverStore}.
 * The query and parsing run on one daemon thread; the book list itself is a
 * volatile snapshot the screensaver views read on the main thread.
 */
final class Library {
    /** Told when the book list changed. Callbacks arrive on a background thread. */
    interface Listener {
        void onLibraryChanged();
    }

    private static final int PAGE_SIZE = 100;
    private static final String SECRET_PLACEHOLDER = "__set__";
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 30_000;

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final CoverStore covers = new CoverStore();
    private final AtomicInteger run = new AtomicInteger();
    private volatile PluginHost host;
    private volatile Config config = Config.empty();
    private volatile List<Book> books = Collections.emptyList();
    private volatile ExecutorService fetcher;
    private volatile boolean stopped;

    void start(PluginHost host) {
        this.host = host;
        stopped = false;
        fetcher = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "bookorbit-books");
            thread.setDaemon(true);
            return thread;
        });
        try {
            covers.start(new java.io.File(host.dataDirectory(), "covers"));
        } catch (UnsupportedOperationException | LinkageError olderHost) {
            covers.start(null);
        }
    }

    void stop() {
        stopped = true;
        run.incrementAndGet();
        ExecutorService pool = fetcher;
        fetcher = null;
        if (pool != null) pool.shutdownNow();
        covers.stop();
        host = null;
    }

    void listen(Listener listener) {
        listeners.add(listener);
    }

    void unlisten(Listener listener) {
        listeners.remove(listener);
    }

    CoverStore covers() {
        return covers;
    }

    List<Book> books() {
        return books;
    }

    Config config() {
        return config;
    }

    /**
     * Applies new settings. Returns true when anything that changes the query
     * changed, so the caller knows to fetch again.
     */
    boolean configure(Map<String, Object> settings) {
        Config previous = config;
        Config next = Config.from(settings, previous.apiKey);
        config = next;
        return !next.sameQuery(previous);
    }

    /** Fetches the finished books for the current configuration. */
    void refresh() {
        PluginHost current = host;
        ExecutorService pool = fetcher;
        if (current == null || pool == null || stopped) return;
        final Config cfg = config;
        if (cfg.serverUrl.isEmpty() || cfg.apiKey.isEmpty()) {
            books = Collections.emptyList();
            notifyListeners();
            current.status("Add your BookOrbit server address and API key to show your finished books.", false);
            return;
        }
        if (!cfg.apiKey.startsWith(BookOrbitPlugin.KEY_PREFIX)) {
            books = Collections.emptyList();
            notifyListeners();
            current.log("BookOrbit API key has an unexpected format: " + cfg.apiKey.length()
                    + " characters, does not start with " + BookOrbitPlugin.KEY_PREFIX);
            current.status("That API key does not look like a BookOrbit key. Copy the whole key from BookOrbit's API keys page; it starts with "
                    + BookOrbitPlugin.KEY_PREFIX + ".", true);
            return;
        }
        current.log("BookOrbit fetch: key " + cfg.apiKey.length() + " characters, period " + cfg.period);
        if (BookOrbitPlugin.PERIOD_CUSTOM.equals(cfg.period) && !Dates.customRangeValid(cfg.customStart, cfg.customEnd)) {
            books = Collections.emptyList();
            notifyListeners();
            current.status("Set the custom range as YYYY-MM-DD dates, with the start on or before the end.", true);
            return;
        }
        final int attempt = run.incrementAndGet();
        pool.execute(() -> fetch(cfg, attempt));
    }

    private void fetch(Config cfg, int attempt) {
        PluginHost current = host;
        if (current == null || stopped || attempt != run.get()) return;
        try {
            List<Book> collected = new ArrayList<>();
            int page = 0;
            int total = Integer.MAX_VALUE;
            while (collected.size() < cfg.maxBooks && page * PAGE_SIZE < total) {
                if (stopped || attempt != run.get()) return;
                JSONObject response = post(cfg, page);
                total = response.optInt("total", 0);
                JSONArray items = response.optJSONArray("items");
                if (items == null) break;
                for (int index = 0; index < items.length() && collected.size() < cfg.maxBooks; index++) {
                    Book book = card(items.optJSONObject(index));
                    if (book != null) collected.add(book);
                }
                page++;
                if (items.length() == 0) break;
            }
            if (stopped || attempt != run.get()) return;
            if (cfg.shuffle && collected.size() > 1) Collections.shuffle(collected);
            books = Collections.unmodifiableList(collected);
            notifyListeners();
            covers.prune(books);
            current.status(collected.isEmpty()
                    ? "BookOrbit lists no finished books for this period."
                    : "Showing " + collected.size() + " finished book" + (collected.size() == 1 ? "" : "s") + " from BookOrbit.", false);
        } catch (IOException | JSONException | RuntimeException error) {
            if (!stopped && attempt == run.get()) {
                String detail = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
                if (cfg.serverUrl.startsWith("https") && detail.contains("Handshake")) {
                    detail += " - if your BookOrbit has no HTTPS, use an http:// address";
                }
                current.status("Could not reach BookOrbit: " + detail, true);
            }
        }
    }

    private void notifyListeners() {
        for (Listener listener : listeners) {
            try {
                listener.onLibraryChanged();
            } catch (RuntimeException ignored) {
                // A broken view must not break the fetch.
            }
        }
    }

    private JSONObject post(Config cfg, int page) throws IOException, JSONException {
        HttpURLConnection connection = (HttpURLConnection) new URL(cfg.serverUrl + "/api/v1/books/query").openConnection();
        try {
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Authorization", "Bearer " + cfg.apiKey);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setDoOutput(true);
            byte[] body = requestBody(cfg, page).getBytes(StandardCharsets.UTF_8);
            OutputStream out = connection.getOutputStream();
            out.write(body);
            out.flush();
            int code = connection.getResponseCode();
            InputStream stream = code < 400 ? connection.getInputStream() : connection.getErrorStream();
            String text = readCapped(stream);
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code + describe(text));
            return new JSONObject(text);
        } finally {
            connection.disconnect();
        }
    }

    private static String describe(String body) {
        if (body == null || body.isEmpty()) return "";
        try {
            JSONObject error = new JSONObject(body);
            String code = error.optString("errorCode", "");
            String message = error.optString("message", "");
            if (!code.isEmpty() || !message.isEmpty()) return " " + (code + " " + message).trim();
        } catch (JSONException ignored) {
            // A plain error body is fine on its own.
        }
        return "";
    }

    private static String readCapped(InputStream stream) throws IOException {
        if (stream == null) return "";
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = stream.read(chunk)) != -1) {
            if (buffer.size() + read > MAX_RESPONSE_BYTES) throw new IOException("Response too large");
            buffer.write(chunk, 0, read);
        }
        stream.close();
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }

    /** The POST body for one page, as BookOrbit's {@code POST /books/query} expects it. */
    static String requestBody(Config cfg, int page) throws JSONException {
        JSONArray rules = new JSONArray();
        JSONObject statusRule = new JSONObject();
        statusRule.put("type", "rule");
        statusRule.put("field", "readStatus");
        statusRule.put("operator", "includesAny");
        statusRule.put("value", new JSONArray(cfg.statuses));
        rules.put(statusRule);
        Map<String, Object> finished = Dates.finishedRule(cfg.period, cfg.customStart, cfg.customEnd);
        if (finished != null) rules.put(new JSONObject(finished));
        JSONObject filter = new JSONObject();
        filter.put("type", "group");
        filter.put("join", "AND");
        filter.put("rules", rules);
        JSONObject sort = new JSONObject();
        sort.put("field", "finishedAt");
        sort.put("dir", "desc");
        JSONObject pagination = new JSONObject();
        pagination.put("page", page);
        pagination.put("size", PAGE_SIZE);
        JSONObject query = new JSONObject();
        query.put("filter", filter);
        query.put("sort", new JSONArray().put(sort));
        query.put("pagination", pagination);
        return query.toString();
    }

    /** One book card from the query response, or null when it is not worth showing. */
    static Book card(JSONObject card) {
        if (card == null || card.isNull("id")) return null;
        long id = card.optLong("id", -1);
        if (id < 0) return null;
        List<String> authorNames = new ArrayList<>();
        JSONArray authors = card.optJSONArray("authors");
        if (authors != null) {
            for (int index = 0; index < authors.length(); index++) {
                String name = authors.optString(index, "").trim();
                if (!name.isEmpty()) authorNames.add(name);
            }
        }
        String finishedAt = null;
        JSONObject readStatus = card.optJSONObject("readStatus");
        if (readStatus != null && !readStatus.isNull("finishedAt")) finishedAt = readStatus.optString("finishedAt", null);
        return new Book(id,
                card.isNull("title") ? "" : card.optString("title", ""),
                String.join(", ", authorNames),
                finishedAt,
                card.optBoolean("hasCover", false),
                card.optString("coverVersion", ""));
    }

    /** The plugin settings the library renders from. */
    static final class Config {
        final String serverUrl;
        final String apiKey;
        final List<String> statuses;
        final String period;
        final String customStart;
        final String customEnd;
        final int maxBooks;
        final boolean shuffle;
        final int slideSeconds;
        final boolean showInfo;
        final boolean showDate;
        final boolean crop;
        final int gridMax;

        private Config(String serverUrl, String apiKey, List<String> statuses, String period, String customStart,
                       String customEnd, int maxBooks, boolean shuffle, int slideSeconds, boolean showInfo,
                       boolean showDate, boolean crop, int gridMax) {
            this.serverUrl = serverUrl;
            this.apiKey = apiKey;
            this.statuses = Collections.unmodifiableList(statuses);
            this.period = period;
            this.customStart = customStart;
            this.customEnd = customEnd;
            this.maxBooks = maxBooks;
            this.shuffle = shuffle;
            this.slideSeconds = slideSeconds;
            this.showInfo = showInfo;
            this.showDate = showDate;
            this.crop = crop;
            this.gridMax = gridMax;
        }

        static Config empty() {
            return new Config("", "", Collections.singletonList("read"), BookOrbitPlugin.PERIOD_CALENDAR_YEAR,
                    "", "", 100, false, 8, true, true, true, 24);
        }

        static Config from(Map<String, Object> settings) {
            return from(settings, "");
        }

        static Config from(Map<String, Object> settings, String previousApiKey) {
            List<String> statuses = new ArrayList<>();
            statuses.add("read");
            statuses.add("skimmed");
            if (Boolean.TRUE.equals(settings.get("includeAbandoned"))) statuses.add("abandoned");
            int maxBooks = number(settings.get("maxBooks"), 100, 1, 500);
            int slideSeconds = number(settings.get("slideSeconds"), 8, 3, 120);
            int gridMax = number(settings.get("gridMax"), 24, 4, 60);
            String apiKey = apiKeyText(settings.get("apiKey"));
            if (apiKey.equals(SECRET_PLACEHOLDER)) apiKey = apiKeyText(previousApiKey);
            return new Config(
                    text(settings.get("serverUrl")),
                    apiKey,
                    statuses,
                    label(settings.get("period"), BookOrbitPlugin.PERIOD_CALENDAR_YEAR),
                    text(settings.get("customStart")),
                    text(settings.get("customEnd")),
                    maxBooks,
                    Boolean.TRUE.equals(settings.get("shuffle")),
                    slideSeconds,
                    !Boolean.FALSE.equals(settings.get("slideshowInfo")),
                    !Boolean.FALSE.equals(settings.get("slideshowDate")),
                    !Boolean.FALSE.equals(settings.get("slideshowCrop")),
                    gridMax);
        }

        /** Everything that decides which books come back and in what order. */
        boolean sameQuery(Config other) {
            return serverUrl.equals(other.serverUrl)
                    && apiKey.equals(other.apiKey)
                    && statuses.equals(other.statuses)
                    && period.equals(other.period)
                    && customStart.equals(other.customStart)
                    && customEnd.equals(other.customEnd)
                    && maxBooks == other.maxBooks
                    && shuffle == other.shuffle;
        }

        private static String text(Object value) {
            if (!(value instanceof String)) return "";
            String trimmed = ((String) value).trim();
            while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
            return trimmed;
        }

        /**
         * Cleans up a pasted key: Kiosk Satellite reports saved secrets as a placeholder in some
         * flows, and people paste quotes or a scheme prefix around the token itself.
         */
        private static String apiKeyText(Object value) {
            if (!(value instanceof String)) return "";
            String trimmed = ((String) value).trim();
            if (trimmed.length() >= 2) {
                char first = trimmed.charAt(0);
                char last = trimmed.charAt(trimmed.length() - 1);
                if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
            }
            String lowered = trimmed.toLowerCase(Locale.ROOT);
            if (lowered.startsWith("authorization:")) trimmed = trimmed.substring(trimmed.indexOf(':') + 1).trim();
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("bearer ")) trimmed = trimmed.substring(7).trim();
            else if (trimmed.toLowerCase(Locale.ROOT).startsWith("x-api-key:")) trimmed = trimmed.substring(trimmed.indexOf(':') + 1).trim();
            return trimmed;
        }

        private static String label(Object value, String fallback) {
            return value instanceof String && !((String) value).isEmpty() ? (String) value : fallback;
        }

        private static int number(Object value, int fallback, int min, int max) {
            if (!(value instanceof Number)) return fallback;
            double raw = ((Number) value).doubleValue();
            if (!Double.isFinite(raw)) return fallback;
            return Math.max(min, Math.min(max, (int) Math.round(raw)));
        }
    }
}
