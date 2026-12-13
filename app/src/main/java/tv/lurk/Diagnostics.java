package tv.lurk;

import android.util.Log;
import android.view.Choreographer;

import androidx.annotation.NonNull;
import androidx.media3.common.Format;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.analytics.AnalyticsListener;

/**
 * Playback health in logcat under the tag "LurkDiag": stalls, dropped frames, quality switches,
 * bandwidth, and main-thread freezes. Read with: adb logcat -s LurkDiag
 */
@UnstableApi
final class Diagnostics implements AnalyticsListener {
    static final String TAG = "LurkDiag";
    /** Latest bandwidth estimate in bits per second, for the sticky Auto quality. */
    static volatile long bitrate;
    private long bufferingSince;
    private long lastFrameNs;

    Diagnostics() {
        // Main-thread watchdog: logs any frame gap over 120 ms (UI jank, not video).
        Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
            @Override public void doFrame(long now) {
                if (lastFrameNs != 0) {
                    long gapMs = (now - lastFrameNs) / 1_000_000;
                    if (gapMs > 120) Log.w(TAG, "UI stall " + gapMs + " ms");
                }
                lastFrameNs = now;
                Choreographer.getInstance().postFrameCallback(this);
            }
        });
    }

    @Override
    public void onLoadError(@NonNull EventTime t, @NonNull androidx.media3.exoplayer.source.LoadEventInfo info,
                            @NonNull androidx.media3.exoplayer.source.MediaLoadData data, @NonNull java.io.IOException e,
                            boolean cancelled) {
        Log.w(TAG, "load error " + info.uri.getLastPathSegment() + ": " + e);
    }

    @Override
    public void onPlayerError(@NonNull EventTime t, @NonNull androidx.media3.common.PlaybackException e) {
        Log.e(TAG, "player error " + e.getErrorCodeName(), e);
    }

    @Override
    public void onPositionDiscontinuity(@NonNull EventTime t, @NonNull Player.PositionInfo o,
                                        @NonNull Player.PositionInfo n, int reason) {
        Log.i(TAG, "position jump " + o.positionMs + " -> " + n.positionMs + " reason " + reason);
    }

    @Override
    public void onPlaybackStateChanged(@NonNull EventTime t, int state) {
        if (state == Player.STATE_BUFFERING) {
            bufferingSince = System.currentTimeMillis();
            Log.w(TAG, "buffering at " + t.currentPlaybackPositionMs + " ms, buffered ahead "
                    + (t.totalBufferedDurationMs) + " ms");
        } else if (state == Player.STATE_READY && bufferingSince > 0) {
            Log.w(TAG, "resumed after " + (System.currentTimeMillis() - bufferingSince) + " ms");
            bufferingSince = 0;
        }
    }

    @Override
    public void onDroppedVideoFrames(@NonNull EventTime t, int dropped, long elapsedMs) {
        Log.w(TAG, "dropped " + dropped + " frames in " + elapsedMs + " ms");
    }

    @Override
    public void onVideoInputFormatChanged(@NonNull EventTime t, @NonNull Format f, DecoderReuseEvaluation e) {
        Log.i(TAG, "video " + f.width + "x" + f.height + "@" + f.frameRate + " " + (f.bitrate / 1000) + " kbps");
    }

    @Override
    public void onBandwidthEstimate(@NonNull EventTime t, int loadMs, long bytes, long bitrateEstimate) {
        bitrate = bitrateEstimate;
        Log.d(TAG, "bandwidth " + (bitrateEstimate / 1000) + " kbps");
    }

    @Override
    public void onVideoDecoderInitialized(@NonNull EventTime t, @NonNull String name, long initMs, long initDurationMs) {
        Log.i(TAG, "decoder " + name);
    }
}
