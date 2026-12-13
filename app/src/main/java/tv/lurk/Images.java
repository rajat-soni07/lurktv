package tv.lurk;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import okhttp3.Request;
import okhttp3.Response;

/**
 * A small image loader: thumbnails into ImageViews, and emotes (animated GIF/WebP on Android 9+)
 * as shared Drawables. Disk caching comes from OkHttp's HTTP cache.
 */
public final class Images {
    public interface Callback { void done(Drawable d); }

    private static final LruCache<String, Bitmap> thumbs = new LruCache<>(24 * 1024 * 1024) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
    };
    private static final LruCache<String, Drawable> emotes = new LruCache<>(500);
    private static final Map<String, List<Callback>> pending = new HashMap<>();
    /** Emotes get their own download pool so a busy chat doesn't wait behind thumbnails. */
    private static final java.util.concurrent.ExecutorService emotePool =
            java.util.concurrent.Executors.newFixedThreadPool(8);

    /** Every animated emote drawable reports frames here; the chat view registers to redraw. */
    public static final Drawable.Callback ANIMATOR = new Drawable.Callback() {
        @Override public void invalidateDrawable(Drawable who) { if (animHost != null) animHost.run(); }
        @Override public void scheduleDrawable(Drawable who, Runnable what, long when) {
            App.uiDelayed(what, Math.max(0, when - android.os.SystemClock.uptimeMillis()));
        }
        @Override public void unscheduleDrawable(Drawable who, Runnable what) { App.cancelUi(what); }
    };
    private static Runnable animHost;

    public static void setAnimationHost(Runnable r) { animHost = r; }

    private Images() {}

    public static void thumb(ImageView iv, String url, int widthPx) {
        iv.setTag(R.id.tag_url, url);
        if (url == null || url.isEmpty()) { iv.setImageDrawable(null); return; }
        Bitmap cached = thumbs.get(url);
        if (cached != null) { iv.setImageBitmap(cached); return; }
        iv.setImageDrawable(null);
        App.bg(() -> {
            try {
                byte[] bytes = fetch(url);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
                int sample = 1;
                while (o.outWidth / (sample * 2) >= widthPx) sample *= 2;
                o = new BitmapFactory.Options();
                o.inSampleSize = sample;
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                Bitmap b = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
                if (b == null) return;
                thumbs.put(url, b);
                App.ui(() -> { if (url.equals(iv.getTag(R.id.tag_url))) iv.setImageBitmap(b); });
            } catch (IOException ignored) {
            }
        });
    }

    /** Returns a cached emote right away, or null and calls back once it is loaded. */
    public static Drawable emote(String url, Callback cb) {
        Drawable d = emotes.get(url);
        if (d != null) return d;
        synchronized (pending) {
            List<Callback> list = pending.get(url);
            if (list != null) { list.add(cb); return null; }
            list = new ArrayList<>();
            list.add(cb);
            pending.put(url, list);
        }
        emotePool.execute(() -> {
            Drawable loaded = null;
            try { loaded = decode(fetch(url)); } catch (IOException | RuntimeException ignored) { }
            Drawable fin = loaded;
            App.ui(() -> {
                if (fin != null) {
                    // On Android 9+ the render thread animates these by itself, without
                    // repainting the chat text. No callback, so no full-chat redraws.
                    if (fin instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) fin).start();
                    emotes.put(url, fin);
                }
                List<Callback> l;
                synchronized (pending) { l = pending.remove(url); }
                if (l != null && fin != null) for (Callback c : l) c.done(fin);
            });
        });
        return null;
    }

    private static Drawable decode(byte[] bytes) throws IOException {
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.Source src = ImageDecoder.createSource(ByteBuffer.wrap(bytes));
            Drawable d = ImageDecoder.decodeDrawable(src);
            if (d instanceof AnimatedImageDrawable) {
                AnimatedImageDrawable a = (AnimatedImageDrawable) d;
                a.setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
                if (!Prefs.animatedEmotes()) {
                    // Freeze on the first frame: draw it once into a bitmap.
                    Bitmap b = Bitmap.createBitmap(Math.max(1, a.getIntrinsicWidth()), Math.max(1, a.getIntrinsicHeight()),
                            Bitmap.Config.ARGB_8888);
                    a.setBounds(0, 0, b.getWidth(), b.getHeight());
                    a.draw(new android.graphics.Canvas(b));
                    return new BitmapDrawable(App.get().getResources(), b);
                }
            }
            return d;
        }
        Bitmap b = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (b == null) throw new IOException("Unsupported image");
        return new BitmapDrawable(App.get().getResources(), b);
    }

    static byte[] fetch(String url) throws IOException {
        Request req = new Request.Builder().url(url).build();
        try (Response r = App.http().newCall(req).execute()) {
            if (!r.isSuccessful() || r.body() == null) throw new IOException("HTTP " + r.code());
            return r.body().bytes();
        }
    }
}
