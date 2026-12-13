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
import java.util.List;
import java.util.Map;

/**
 * Passes every request through to the network, but reads media playlists (.m3u8 that are not the
 * master) in full first and reports whether they carry ad segments. The player uses that to hide
 * and mute a mid-roll and to look for an ad-free copy of the stream.
 */
@UnstableApi
final class AdWatchDataSource implements DataSource {
    interface Listener { void onMediaPlaylist(boolean hasAds); }

    static final class Factory implements DataSource.Factory {
        private final DataSource.Factory upstream;
        private final Listener listener;

        Factory(DataSource.Factory upstream, Listener listener) {
            this.upstream = upstream;
            this.listener = listener;
        }

        @NonNull
        @Override
        public DataSource createDataSource() {
            return new AdWatchDataSource(upstream.createDataSource(), listener);
        }
    }

    private final DataSource upstream;
    private final Listener listener;
    private byte[] buffer;
    private int pos;
    private Uri uri;

    AdWatchDataSource(DataSource upstream, Listener listener) {
        this.upstream = upstream;
        this.listener = listener;
    }

    @Override
    public void addTransferListener(@NonNull TransferListener t) { upstream.addTransferListener(t); }

    @Override
    public long open(@NonNull DataSpec spec) throws IOException {
        uri = spec.uri;
        String path = uri.getPath();
        String host = uri.getHost();
        boolean mediaPlaylist = path != null && path.endsWith(".m3u8") && host != null && !host.contains("usher");
        if (!mediaPlaylist) {
            buffer = null;
            return upstream.open(spec);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            upstream.open(spec);
            byte[] chunk = new byte[16 * 1024];
            int n;
            while ((n = upstream.read(chunk, 0, chunk.length)) != C.RESULT_END_OF_INPUT) out.write(chunk, 0, n);
        } finally {
            upstream.close();
        }
        buffer = out.toByteArray();
        pos = 0;
        listener.onMediaPlaylist(Playback.containsAds(new String(buffer, StandardCharsets.UTF_8)));
        return buffer.length;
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
    public Map<String, List<String>> getResponseHeaders() { return upstream.getResponseHeaders(); }

    @Override
    public void close() throws IOException {
        if (buffer != null) buffer = null;
        else upstream.close();
    }
}
