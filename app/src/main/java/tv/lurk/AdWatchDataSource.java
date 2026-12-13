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
            return upstream.open(spec);
        }
        boolean master = host != null && host.contains("usher");
        String url = uri.toString();
        String text;
        if (master) {
            text = read(spec);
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
        buffer = text.getBytes(StandardCharsets.UTF_8);
        pos = 0;
        return buffer.length;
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
