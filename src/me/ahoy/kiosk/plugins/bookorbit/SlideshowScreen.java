// SPDX-License-Identifier: Apache-2.0
// SPDX-License-Identifier: Apache-2.0
package me.ahoy.kiosk.plugins.bookorbit;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;
import java.util.Locale;
import me.jxl.kiosk.plugins.KsTheme;
import me.jxl.kiosk.plugins.OverlayFactory;

/**
 * One cover at a time, crossfading to the next, with the title, author and
 * finished date on a gradient at the bottom. KS owns when the screensaver
 * shows; this only decides what it draws and how fast it turns the page.
 */
final class SlideshowScreen implements OverlayFactory {
    private static final long FADE_MS = 700;
    private static final long CHECK_MS = 1000;

    private final Library library;
    private final Listener listener = new Listener();
    /** Created in create, on the main thread. */
    private volatile Handler handler;
    private final Runnable tickTask = this::tick;
    private int index;
    private Slide slide;
    private long bookId = -1;

    SlideshowScreen(Library library) {
        this.library = library;
    }

    @Override
    public View create(Context context, KsTheme theme) {
        handler = new Handler(Looper.getMainLooper());
        slide = new Slide(context, theme);
        library.listen(listener);
        library.covers().listen(listener);
        tick();
        return slide;
    }

    @Override
    public void onDestroy(View view) {
        Handler current = handler;
        if (current != null) current.removeCallbacksAndMessages(null);
        library.unlisten(listener);
        library.covers().unlisten(listener);
        slide = null;
        bookId = -1;
    }

    /** Runs on the main thread only, through the handler. */
    private void tick() {
        if (handler == null) return;
        Slide view = slide;
        if (view == null) return;
        List<Book> books = library.books();
        Library.Config config = library.config();
        if (books.isEmpty()) {
            view.empty();
            schedule(config);
            return;
        }
        if (index >= books.size()) index = 0;
        Book book = books.get(index);
        bookId = book.id;
        Bitmap bitmap = library.covers().cached(book);
        view.show(book, bitmap, config);
        index = (index + 1) % books.size();
        library.covers().prefetch(books.get(index));
        schedule(config);
    }

    private void schedule(Library.Config config) {
        handler.removeCallbacks(tickTask);
        handler.postDelayed(tickTask, Math.max(CHECK_MS, config.slideSeconds * 1000L));
    }

    private class Listener implements Library.Listener, CoverStore.Listener {
        @Override
        public void onLibraryChanged() {
            Handler current = handler;
            if (current == null) return;
            current.post(() -> {
                if (slide == null) return;
                List<Book> books = library.books();
                for (int position = 0; position < books.size(); position++) {
                    if (books.get(position).id == bookId) {
                        index = position;
                        break;
                    }
                }
                tick();
            });
        }

        @Override
        public void onCoverReady(long readyId) {
            Handler current = handler;
            if (current == null) return;
            current.post(() -> {
                Slide view = slide;
                if (view == null || readyId != bookId) return;
                for (Book book : library.books()) {
                    if (book.id == readyId) {
                        Bitmap bitmap = library.covers().cached(book);
                        if (bitmap != null) view.showCover(book, bitmap);
                        break;
                    }
                }
            });
        }
    }

    /** One screensaver surface. KS may build it again after an Activity restart. */
    private static final class Slide extends FrameLayout {
        final ImageView front;
        final ImageView back;
        final TextView message;
        final LinearLayout info;
        final TextView title;
        final TextView subtitle;
        ImageView showing;
        Book showingBook;

        Slide(Context context, KsTheme theme) {
            super(context);
            setBackgroundColor(Color.BLACK);
            front = new ImageView(context);
            back = new ImageView(context);
            front.setScaleType(ImageView.ScaleType.FIT_CENTER);
            back.setScaleType(ImageView.ScaleType.FIT_CENTER);
            addView(front, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            addView(back, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            back.setAlpha(0f);
            showing = front;

            message = new TextView(context);
            message.setGravity(Gravity.CENTER);
            theme.styleText(message, 20, 500, "onSurfaceVariant");
            addView(message, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

            info = new LinearLayout(context);
            info.setOrientation(LinearLayout.VERTICAL);
            int pad = theme.px(24);
            info.setPadding(pad, pad * 3, pad, pad);
            info.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] {Color.TRANSPARENT, 0xD9000000, 0xF2000000}));
            title = new TextView(context);
            theme.styleText(title, 26, 600, "onSurface");
            title.setMaxLines(3);
            subtitle = new TextView(context);
            theme.styleText(subtitle, 17, 400, "onSurfaceVariant");
            info.addView(title, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            info.addView(subtitle, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            addView(info, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        }

        void empty() {
            message.setText("No finished books in this period yet");
            message.setVisibility(View.VISIBLE);
            info.setVisibility(View.GONE);
        }

        void show(Book book, Bitmap bitmap, Library.Config config) {
            ImageView.ScaleType scaleType = config.crop ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER;
            front.setScaleType(scaleType);
            back.setScaleType(scaleType);
            describe(book, config);
            boolean shown = showingBook != null && showingBook.id == book.id
                    && showingBook.coverKey().equals(book.coverKey());
            if (shown) return;
            if (bitmap != null) {
                showCover(book, bitmap);
            } else {
                showing.animate().alpha(0f).setDuration(FADE_MS).start();
                showingBook = book;
                message.setText(book.title.isEmpty() ? "No cover" : book.title);
                message.setVisibility(View.VISIBLE);
            }
        }

        void showCover(Book book, Bitmap bitmap) {
            ImageView next = showing == front ? back : front;
            next.setImageBitmap(bitmap);
            next.animate().alpha(1f).setDuration(FADE_MS).start();
            showing.animate().alpha(0f).setDuration(FADE_MS).start();
            showing = next;
            showingBook = book;
            message.setVisibility(View.GONE);
        }

        void describe(Book book, Library.Config config) {
            if (!config.showInfo && !config.showDate) {
                info.setVisibility(View.GONE);
                return;
            }
            info.setVisibility(View.VISIBLE);
            boolean hasTitle = config.showInfo && !book.title.isEmpty();
            title.setVisibility(hasTitle ? View.VISIBLE : View.GONE);
            title.setText(book.title);
            StringBuilder line = new StringBuilder();
            if (config.showInfo) line.append(book.authors);
            String day = Dates.finishedOn(book.finishedAt, Locale.getDefault());
            if (config.showDate && !day.isEmpty()) {
                if (line.length() > 0) line.append("  ·  ");
                line.append("Finished ").append(day);
            }
            subtitle.setVisibility(line.length() > 0 ? View.VISIBLE : View.GONE);
            subtitle.setText(line.toString());
        }
    }
}
