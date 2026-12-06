// SPDX-License-Identifier: Apache-2.0
// SPDX-License-Identifier: Apache-2.0
package me.ahoy.kiosk.plugins.bookorbit;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import java.util.List;
import me.jxl.kiosk.plugins.KsTheme;
import me.jxl.kiosk.plugins.OverlayFactory;

/**
 * A shelf of covers from the period, like a photo album page. The grid adapts
 * to the viewport, including the smaller one beside Now Playing, and fills in
 * as covers arrive.
 */
final class GridScreen implements OverlayFactory {
    private static final float COVER_ASPECT = 1.5f;

    private final Library library;
    private final Listener listener = new Listener();
    private Shelf shelf;

    GridScreen(Library library) {
        this.library = library;
    }

    @Override
    public View create(Context context, KsTheme theme) {
        shelf = new Shelf(context, theme);
        library.listen(listener);
        library.covers().listen(listener);
        return shelf;
    }

    @Override
    public void onDestroy(View view) {
        library.unlisten(listener);
        library.covers().unlisten(listener);
        shelf = null;
    }

    private class Listener implements Library.Listener, CoverStore.Listener {
        @Override
        public void onLibraryChanged() {
            if (shelf != null) shelf.postInvalidate();
        }

        @Override
        public void onCoverReady(long bookId) {
            if (shelf != null) shelf.postInvalidate();
        }
    }

    /** Draws the grid itself, so covers land exactly where they fit. */
    private final class Shelf extends View {
        private final KsTheme theme;
        private final Paint cover = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF cell = new RectF();
        private final RectF fit = new RectF();

        Shelf(Context context, KsTheme theme) {
            super(context);
            this.theme = theme;
            setBackgroundColor(Color.BLACK);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) return;
            List<Book> books = library.books();
            Library.Config config = library.config();
            if (books.isEmpty()) {
                hint(canvas, width, height, "No finished books in this period yet");
                return;
            }
            float gap = theme.px(10);
            float target = theme.px(150);
            int columns = Math.max(2, Math.round(width / (target + gap)));
            float cellWidth = (width - gap * (columns + 1)) / columns;
            float cellHeight = cellWidth * COVER_ASPECT;
            int rows = Math.max(1, (int) ((height - gap) / (cellHeight + gap)));
            int count = Math.min(books.size(), Math.min(columns * rows, config.gridMax));
            if (count <= 0) {
                hint(canvas, width, height, "Raise the cover shelf size in the settings");
                return;
            }
            float totalHeight = rows * cellHeight + (rows + 1) * gap;
            float startY = Math.max(gap, (height - totalHeight) / 2f);
            for (int position = 0; position < count; position++) {
                Book book = books.get(position);
                int column = position % columns;
                int row = position / columns;
                cell.set(gap + column * (cellWidth + gap), startY + gap + row * (cellHeight + gap),
                        gap + column * (cellWidth + gap) + cellWidth, startY + gap + row * (cellHeight + gap) + cellHeight);
                Bitmap bitmap = library.covers().cached(book);
                if (bitmap == null) {
                    cover.setColor(0xFF1C1C1E);
                    canvas.drawRoundRect(cell, theme.px(4), theme.px(4), cover);
                    continue;
                }
                fitInto(bitmap, cell, fit);
                canvas.drawBitmap(bitmap, null, fit, cover);
            }
        }

        private void hint(Canvas canvas, int width, int height, String message) {
            text.setColor(theme.color("onSurfaceVariant"));
            text.setTypeface(theme.typeface(500));
            text.setTextSize(theme.px(18));
            text.setTextAlign(Paint.Align.CENTER);
            float x = width / 2f;
            float y = height / 2f - (text.ascent() + text.descent()) / 2f;
            canvas.drawText(message, x, y, text);
        }

        private void fitInto(Bitmap bitmap, RectF bounds, RectF target) {
            float scale = Math.min(bounds.width() / bitmap.getWidth(), bounds.height() / bitmap.getHeight());
            float width = bitmap.getWidth() * scale;
            float height = bitmap.getHeight() * scale;
            target.set(bounds.centerX() - width / 2f, bounds.centerY() - height / 2f,
                    bounds.centerX() + width / 2f, bounds.centerY() + height / 2f);
        }
    }
}
