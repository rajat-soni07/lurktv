package tv.lurk;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.text.style.ReplacementSpan;

import androidx.annotation.NonNull;

/** Draws an emote inline in chat text, scaled to a fixed height. Empty space until it loads. */
final class EmoteSpan extends ReplacementSpan {
    Drawable drawable;
    private final int height;

    EmoteSpan(Drawable d, int heightPx) {
        this.drawable = d;
        this.height = heightPx;
    }

    private int width() {
        if (drawable == null || drawable.getIntrinsicHeight() <= 0) return height;
        return Math.round(height * drawable.getIntrinsicWidth() / (float) drawable.getIntrinsicHeight());
    }

    @Override
    public int getSize(@NonNull Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
        if (drawable == null) {
            // Not loaded (yet): take the space of the emote's name, drawn as text.
            if (fm != null) paint.getFontMetricsInt(fm);
            return Math.round(paint.measureText(text, start, end));
        }
        if (fm != null) {
            Paint.FontMetricsInt p = paint.getFontMetricsInt();
            int textH = p.descent - p.ascent;
            if (height > textH) {
                int extra = height - textH;
                fm.ascent = p.ascent - extra / 2;
                fm.descent = p.descent + (extra - extra / 2);
            } else {
                fm.ascent = p.ascent;
                fm.descent = p.descent;
            }
            fm.top = fm.ascent;
            fm.bottom = fm.descent;
        }
        return width() + 4;
    }

    @Override
    public void draw(@NonNull Canvas canvas, CharSequence text, int start, int end, float x, int top, int y,
                     int bottom, @NonNull Paint paint) {
        if (drawable == null) {
            int c = paint.getColor();
            paint.setColor(0xFF8A8A94);
            canvas.drawText(text, start, end, x, y, paint);
            paint.setColor(c);
            return;
        }
        int w = width();
        int t = top + (bottom - top - height) / 2;
        // One drawable is shared by every copy of an emote. Animated ones are drawn by the render
        // thread at the end of the frame with whatever bounds were set last, so bounds must stay
        // fixed and each copy is positioned by moving the canvas instead.
        if (drawable.getBounds().width() != w || drawable.getBounds().height() != height) {
            drawable.setBounds(0, 0, w, height);
        }
        canvas.save();
        canvas.translate(x + 2, t);
        drawable.draw(canvas);
        canvas.restore();
    }
}
