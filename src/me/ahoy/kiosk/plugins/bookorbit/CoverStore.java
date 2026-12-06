// SPDX-License-Identifier: Apache-2.0
// SPDX-License-Identifier: Apache-2.0
package me.ahoy.kiosk.plugins.bookorbit;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Cover bitmaps for the book list, downloaded from BookOrbit once and kept on
 * disk in plugin storage plus a small in-memory cache. Views ask for a bitmap
 * and get null back until it is ready; the listener then tells them to redraw.
 * Downloads cap their size, write to a temporary name and rename only what
 * arrived whole, so a cut download never looks complete.
 */
final class CoverStore {
    /** Cover art is ready to draw. Callbacks arrive on a background thread. */
    interface Listener {
        void onCoverReady(long bookId);
    }

    private static final int MAX_DOWNLOAD_BYTES = 6 * 1024 * 1024;
    private static final int MAX_MEMORY_BYTES = 32 * 1024 * 1024;
    /** Longest side of a decoded cover, enough for a full screen slide. */
    private static final int MAX_DECODE_SIDE = 1280;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 20_000;

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Set<String> pending = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    /** Failed request keys with the time they failed, so a hiccup retries after a minute. */
    private final Map<String, Long> failed = new ConcurrentHashMap<String, Long>();
    private static final long RETRY_MS = 60_000;
    /** Simple bounded cache; android.util.LruCache is stubbed in the offline tests. */
    private final Map<String, Bitmap> memory = Collections.synchronizedMap(
            new LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
                    if (bytes.get() <= MAX_MEMORY_BYTES) return false;
                    Bitmap dropped = eldest.getValue();
                    if (dropped != null) bytes.addAndGet(-bytesOf(dropped));
                    return true;
                }
            });
    private final java.util.concurrent.atomic.AtomicInteger bytes = new java.util.concurrent.atomic.AtomicInteger();
    private final ExecutorService pool = Executors.newFixedThreadPool(2, task -> {
        Thread thread = new Thread(task, "bookorbit-covers");
        thread.setDaemon(true);
        return thread;
    });
    private volatile File directory;
    private volatile String authorization = "";
    private volatile boolean stopped;

    /** @param coversDirectory the plugin's covers folder, or null when plugin storage is unavailable. */
    void start(File coversDirectory) {
        directory = coversDirectory;
        if (coversDirectory != null) coversDirectory.mkdirs();
    }

    void setAuthorization(String apiKey) {
        this.authorization = apiKey == null || apiKey.isEmpty() ? "" : "Bearer " + apiKey;
    }

    void stop() {
        stopped = true;
        pool.shutdownNow();
    }

    void listen(Listener listener) {
        listeners.add(listener);
    }

    void unlisten(Listener listener) {
        listeners.remove(listener);
    }

    /** The cached bitmap, or null. A null answer queues the download. */
    Bitmap cached(Book book) {
        Bitmap bitmap = memory.get(book.coverKey());
        if (bitmap == null) request(book);
        return bitmap;
    }

    /** Warms the cache without needing the answer now, for the next slide. */
    void prefetch(Book book) {
        if (book != null) request(book);
    }

    private void request(Book book) {
        String key = book.coverKey();
        Long failedAt = failed.get(key);
        if (failedAt != null && System.currentTimeMillis() - failedAt < RETRY_MS) return;
        if (stopped) return;
        synchronized (memory) {
            if (memory.containsKey(key) || !pending.add(key)) return;
        }
        pool.execute(() -> {
            try {
                if (stopped) return;
                Bitmap bitmap = load(book);
                if (bitmap != null) {
                    bytes.addAndGet(bytesOf(bitmap));
                    memory.put(key, bitmap);
                    failed.remove(key);
                    for (Listener listener : listeners) {
                        try {
                            listener.onCoverReady(book.id);
                        } catch (RuntimeException ignored) {
                            // A broken view must not break the download.
                        }
                    }
                } else {
                    failed.put(key, System.currentTimeMillis());
                }
            } catch (RuntimeException | IOException error) {
                failed.put(key, System.currentTimeMillis());
            } finally {
                pending.remove(key);
            }
        });
    }

    private Bitmap load(Book book) throws IOException {
        File file = fileFor(book);
        if (file == null) return null;
        if (!file.isFile() && book.hasCover && !authorization.isEmpty()) download(book, file);
        if (!file.isFile()) return null;
        return decode(file);
    }

    private File fileFor(Book book) {
        File dir = directory;
        if (dir == null || !book.hasCover) return null;
        return new File(dir, book.id + "-" + safe(book.coverVersion) + ".img");
    }

    private void download(Book book, File file) throws IOException {
        File part = new File(file.getParentFile(), file.getName() + ".part");
        HttpURLConnection connection = (HttpURLConnection) new URL(url(book)).openConnection();
        try {
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("Authorization", authorization);
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            InputStream in = connection.getInputStream();
            OutputStream out = new FileOutputStream(part);
            byte[] chunk = new byte[8192];
            int total = 0;
            int read;
            while ((read = in.read(chunk)) != -1) {
                if (stopped) {
                    in.close();
                    out.close();
                    part.delete();
                    throw new IOException("Stopped");
                }
                total += read;
                if (total > MAX_DOWNLOAD_BYTES) {
                    in.close();
                    out.close();
                    part.delete();
                    throw new IOException("Cover too large");
                }
                out.write(chunk, 0, read);
            }
            in.close();
            out.close();
            if (!part.renameTo(file)) {
                part.delete();
                throw new IOException("Could not store the cover");
            }
        } catch (IOException error) {
            if (part.exists()) part.delete();
            throw error;
        } finally {
            connection.disconnect();
        }
    }

    private String url(Book book) {
        return serverUrl + "/api/v1/books/" + book.id + "/thumbnail";
    }

    private volatile String serverUrl = "";

    void setServerUrl(String serverUrl) {
        String trimmed = serverUrl == null ? "" : serverUrl.trim();
        while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
        this.serverUrl = trimmed;
    }

    private static Bitmap decode(File file) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight);
        return BitmapFactory.decodeFile(file.getAbsolutePath(), options);
    }

    private static int sampleSize(int width, int height) {
        int sample = 1;
        int longest = Math.max(width, height);
        while (longest / (sample * 2) >= MAX_DECODE_SIDE) sample *= 2;
        return sample;
    }

    private static int bytesOf(Bitmap bitmap) {
        return bitmap == null ? 0 : bitmap.getRowBytes() * bitmap.getHeight();
    }

    private static String safe(String version) {
        String cleaned = version == null ? "" : version.replaceAll("[^A-Za-z0-9._-]", "_");
        return cleaned.isEmpty() ? "0" : cleaned;
    }

    /** Deletes cached covers that no book in the list needs any more. */
    void prune(List<Book> books) {
        File dir = directory;
        if (dir == null || !dir.isDirectory()) return;
        Set<String> keep = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
        for (Book book : books) keep.add(book.id + "-" + safe(book.coverVersion) + ".img");
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (!keep.contains(file.getName()) && System.currentTimeMillis() - file.lastModified() > 24 * 60 * 60 * 1000L) {
                file.delete();
            }
        }
    }
}
