package tv.lurk;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.FrameLayout;

/** A FrameLayout whose height follows its width (16:9 by default). */
public final class AspectFrame extends FrameLayout {
    private float ratio = 9f / 16f;

    public AspectFrame(Context c) { super(c); }

    public AspectFrame(Context c, AttributeSet a) { super(c, a); }

    public void setRatio(float heightOverWidth) {
        if (ratio != heightOverWidth) {
            ratio = heightOverWidth;
            requestLayout();
        }
    }

    @Override
    protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w);
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(Math.round(width * ratio), MeasureSpec.EXACTLY));
    }
}
