package tv.lurk;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Passes video segments straight through, but reads playlists in full first. The master playlist
 * tells the {@link AdSwapper} which URL is which rendition; each media playlist goes through the
 * swapper, which hands back an ad-free backup copy's playlist during an ad break. The listener
 * hears what happened, so the player can show a note or, as a last resort, hide and mute the ad.
 */
@UnstableApi
final class AdWatchDataSource implements DataSource {
    interface Listener { void onAdState(AdSwapper.State state); }

    static final class Factory implements DataSource.Factory {
        private final DataSource.Factory upstream;
        private final Listener listener;
        /** Null for VODs. */
        volatile AdSwapper swapper;

        Factory(DataSource.Factory upstream, Listener listener) {
            this.upstream = upstream;
            this.listener = listener;
        }

        @NonNull
        @Override
        public DataSource createDataSource() {
            return new AdWatchDataSource(upstream, upstream.createDataSource(), listener, swapper);
        }
    }

    private final DataSource.Factory upstreamFactory;
    private final DataSource upstream;
    private final Listener listener;
    private final AdSwapper swapper;
    private byte[] buffer;
    private int pos;
    private static int segmentsLogged;
    static void resetLog() { segmentsLogged = 0; }
    private Uri uri;

    AdWatchDataSource(DataSource.Factory upstreamFactory, DataSource upstream, Listener listener, AdSwapper swapper) {
        this.upstreamFactory = upstreamFactory;
        this.upstream = upstream;
        this.listener = listener;
        this.swapper = swapper;
    }

    @Override
    public void addTransferListener(@NonNull TransferListener t) { upstream.addTransferListener(t); }

    @Override
    public long open(@NonNull DataSpec spec) throws IOException {
        uri = spec.uri;
        String path = uri.getPath();
        String host = uri.getHost();
        boolean playlist = path != null && path.endsWith(".m3u8");
        if (!playlist) {
            buffer = null;
            if (segmentsLogged < 3) { segmentsLogged++; PlayerActivity.mark("segment open " + uri.getLastPathSegment()); }
            return upstream.open(spec);
        }
        boolean master = host != null && host.contains("usher");
        String url = uri.toString();
        String text;
        if (master) {
            text = preferredFirst(read(spec));
            if (swapper != null) swapper.onMaster(text);
        } else if (swapper != null && swapper.isMainMedia(url)) {
            String mainText = swapper.usingBackup() ? null : read(spec);
            AdSwapper.Result r = swapper.serve(url, mainText, this::fetch);
            text = r.text;
            listener.onAdState(r.state);
        } else {
            text = read(spec);
            listener.onAdState(Playback.containsAds(text) ? AdSwapper.State.COVERED : AdSwapper.State.CLEAN);
        }
        PlayerActivity.mark((master ? "master" : "media") + " playlist served");
        buffer = text.getBytes(StandardCharsets.UTF_8);
        pos = 0;
        return buffer.length;
    }

    /**
     * The player loads the first variant in the master playlist before it picks one, then loads the
     * one it picked. Listing the likely pick first (the default quality, else 720p60) saves that
     * extra round trip, about 1.5 s on this TV.
     */
    static String preferredFirst(String master) {
        int q = Prefs.quality();
        String[] lines = master.split("\n");
        java.util.List<String> head = new java.util.ArrayList<>();
        java.util.List<java.util.List<String>> variants = new java.util.ArrayList<>();
        java.util.List<String> cur = null;
        for (String l : lines) {
            if (l.startsWith("#EXT-X-MEDIA:") || (l.startsWith("#EXT-X-STREAM-INF") && cur == null)) {
                cur = new java.util.ArrayList<>();
                variants.add(cur);
            }
            if (cur == null) { head.add(l); continue; }
            cur.add(l);
            if (!l.startsWith("#") && !l.trim().isEmpty()) cur = null;
        }
        int pick = -1;
        for (int i = 0; i < variants.size() && pick < 0; i++) {
            String v = String.join("\n", variants.get(i));
            if (q > 0 ? v.contains("RESOLUTION=") && v.matches("(?s).*RESOLUTION=\\d+x" + q + "\\b.*")
                      : v.contains("VIDEO=\"720p60\"")) pick = i;
        }
        if (pick <= 0) return master;
        variants.add(0, variants.remove(pick));
        StringBuilder sb = new StringBuilder();
        for (String l : head) sb.append(l).append('\n');
        for (java.util.List<String> v : variants) for (String l : v) sb.append(l).append('\n');
        return sb.toString();
    }

    private String read(DataSpec spec) throws IOException {
        try {
            upstream.open(spec);
            return drain(upstream);
        } finally {
            upstream.close();
        }
    }

    /** Fetches another playlist (a backup copy's) through a fresh upstream source. */
    private String fetch(String url) throws IOException {
        DataSource ds = upstreamFactory.createDataSource();
        try {
            ds.open(new DataSpec(Uri.parse(url)));
            return drain(ds);
        } finally {
            ds.close();
        }
    }

    private static String drain(DataSource ds) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[16 * 1024];
        int n;
        while ((n = ds.read(chunk, 0, chunk.length)) != C.RESULT_END_OF_INPUT) out.write(chunk, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    @Override
    public int read(@NonNull byte[] target, int offset, int length) throws IOException {
        if (buffer == null) return upstream.read(target, offset, length);
        if (length == 0) return 0;
        if (pos >= buffer.length) return C.RESULT_END_OF_INPUT;
        int n = Math.min(length, buffer.length - pos);
        System.arraycopy(buffer, pos, target, offset, n);
        pos += n;
        return n;
    }

    @Nullable
    @Override
    public Uri getUri() { return buffer != null ? uri : upstream.getUri(); }

    @NonNull
    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return buffer != null ? Collections.emptyMap() : upstream.getResponseHeaders();
    }

    @Override
    public void close() throws IOException {
        if (buffer != null) buffer = null;
        else upstream.close();
    }
}
