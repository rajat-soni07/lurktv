package tv.lurk;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/** The VOD seek bar: rounded track, buffered layer, purple progress and a ringed knob. */
public final class SeekBarView extends View {
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint buffered = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint progress = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private long duration = 1, position, bufferedPos;

    public SeekBarView(Context c, AttributeSet a) {
        super(c, a);
        track.setColor(0x26FFFFFF);
        buffered.setColor(0x40FFFFFF);
        progress.setColor(0xFF9146FF);
        knob.setColor(0xFFFFFFFF);
        ring.setColor(0xFF9146FF);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(Util.dp(c, 3));
    }

    public void set(long durationMs, long positionMs, long bufferedMs) {
        duration = Math.max(1, durationMs);
        position = Math.max(0, Math.min(positionMs, duration));
        bufferedPos = Math.max(position, Math.min(bufferedMs, duration));
        invalidate();
    }

    /** Horizontal centre of the knob, for placing the preview above it. */
    public float knobX() {
        float pad = getHeight() / 2f;
        return pad + (getWidth() - 2 * pad) * position / (float) duration;
    }

    @Override
    protected void onDraw(Canvas c) {
        float h = getHeight();
        float pad = h / 2f;
        float w = getWidth() - 2 * pad;
        float th = Util.dp(getContext(), 6);
        float top = (h - th) / 2f, rad = th / 2f;
        r.set(pad, top, pad + w, top + th);
        c.drawRoundRect(r, rad, rad, track);
        r.set(pad, top, pad + w * bufferedPos / duration, top + th);
        c.drawRoundRect(r, rad, rad, buffered);
        float x = pad + w * position / duration;
        r.set(pad, top, x, top + th);
        c.drawRoundRect(r, rad, rad, progress);
        float kr = Util.dp(getContext(), 8);
        c.drawCircle(x, h / 2f, kr, knob);
        c.drawCircle(x, h / 2f, kr - ring.getStrokeWidth() / 2f, ring);
    }
}
