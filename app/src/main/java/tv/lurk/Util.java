package tv.lurk;

import android.content.Context;
import android.util.TypedValue;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

final class Util {
    private Util() {}

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static String count(int n) {
        if (n >= 1_000_000) return String.format(Locale.US, "%.1fM", n / 1_000_000f);
        if (n >= 10_000) return String.format(Locale.US, "%.0fK", n / 1000f);
        if (n >= 1000) return String.format(Locale.US, "%.1fK", n / 1000f);
        return String.valueOf(n);
    }

    static String clock(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec) : String.format(Locale.US, "%d:%02d", m, sec);
    }

    static String ago(String iso) {
        try {
            Duration d = Duration.between(Instant.parse(iso), Instant.now());
            long days = d.toDays();
            if (days >= 14) return (days / 7) + " weeks ago";
            if (days >= 7) return "1 week ago";
            if (days >= 2) return days + " days ago";
            if (days == 1) return "yesterday";
            long h = d.toHours();
            return h <= 1 ? "just now" : h + " hours ago";
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** Clips a view to a circle, whatever its background or image. */
    static void round(android.view.View v) {
        v.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(android.view.View view, android.graphics.Outline o) {
                o.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        v.setClipToOutline(true);
    }
}
