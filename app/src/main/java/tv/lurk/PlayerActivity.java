package tv.lurk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The player, live or VOD.
 * Remote: OK shows the info bar (pauses a VOD), long-press OK or Menu opens the menu,
 * Left/Right seek a VOD (hold to go faster), Back closes overlays, then the player.
 */
@OptIn(markerClass = UnstableApi.class)
public final class PlayerActivity extends Activity {

    static Intent live(Context c, String login, String name, String channelId, String title, String game, int viewers) {
        return new Intent(c, PlayerActivity.class).putExtra("login", login).putExtra("name", name)
                .putExtra("channel_id", channelId).putExtra("title", title).putExtra("game", game)
                .putExtra("viewers", viewers);
    }

    static Intent vod(Context c, String login, String name, String vodId, String title, int lengthSeconds) {
        return new Intent(c, PlayerActivity.class).putExtra("login", login).putExtra("name", name)
                .putExtra("vod_id", vodId).putExtra("title", title).putExtra("length", lengthSeconds);
    }

    // Views
    private PlayerView playerView;
    private View loading, adCover, info, seekArea, previewLane, preview, pointsBar;
    private LinearLayout chatPanel, menu;
    private RecyclerView chatList;
    private TextView infoTitle, infoSub, time, previewTime, points, pointsNote, toast, adNote;
    private ImageView previewImg;
    private SeekBarView seekBar;

    // State
    private String login, name, channelId, vodId, title, game;
    private int viewers;
    private boolean isVod;
    private ExoPlayer player;
    private HlsMediaSource.Factory sourceFactory;
    private int candidate;
    private AdWatchDataSource.Factory adSource;
    private VodChat vodChat;
    private long lastSeekAt;
    private boolean swapNoted;
    private int retries;
    private boolean adBreak;
    private int chatMode;
    private int chatWidth;
    private ChatClient chat;
    private ChatAdapter chatAdapter;
    private final Emotes emotes = new Emotes();
    private Points pointsWorker;
    private boolean longPress;
    private boolean qualityApplied;
    private boolean stopped;
    /** Sticky Auto: the quality Auto settled on, or null while still measuring. */
    private Quality autoQuality;
    private boolean wasReady;
    private long lastQualityChange;
    private final Runnable autoPick = this::autoPick;

    // Seeking
    private long pendingSeek = -1;
    private final Runnable commitSeek = this::commitSeek;
    private Storyboard storyboard;

    private final Runnable hideInfo = () -> info.setVisibility(View.GONE);
    private final Runnable hideToast = () -> toast.setVisibility(View.GONE);
    private final Runnable showCover = this::showAdCover;
    private final Runnable hideCover = this::hideAdCover;
    private final Runnable tickInfo = new Runnable() {
        @Override public void run() {
            if (info.getVisibility() == View.VISIBLE) updateSeek();
            App.uiDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_player);
        Intent in = getIntent();
        login = in.getStringExtra("login");
        name = in.getStringExtra("name");
        channelId = in.getStringExtra("channel_id");
        vodId = in.getStringExtra("vod_id");
        title = in.getStringExtra("title");
        game = in.getStringExtra("game");
        viewers = in.getIntExtra("viewers", 0);
        isVod = vodId != null;

        playerView = findViewById(R.id.player);
        loading = findViewById(R.id.loading);
        adCover = findViewById(R.id.ad_cover);
        adNote = findViewById(R.id.ad_note);
        info = findViewById(R.id.info);
        seekArea = findViewById(R.id.seek_area);
        previewLane = findViewById(R.id.preview_lane);
        preview = findViewById(R.id.preview);
        previewImg = findViewById(R.id.preview_img);
        previewTime = findViewById(R.id.preview_time);
        seekBar = findViewById(R.id.seekbar);
        time = findViewById(R.id.time);
        infoTitle = findViewById(R.id.info_title);
        infoSub = findViewById(R.id.info_sub);
        chatPanel = findViewById(R.id.chat_panel);
        chatList = findViewById(R.id.chat);
        pointsBar = findViewById(R.id.points_bar);
        points = findViewById(R.id.points);
        pointsNote = findViewById(R.id.points_note);
        menu = findViewById(R.id.menu);
        toast = findViewById(R.id.toast);


        setupPlayer();
        chatMode = Prefs.chatMode();
        setupChat();
        if (isVod) {
            seekArea.setVisibility(View.VISIBLE);
            pointsBar.setVisibility(View.GONE); // points come from live watching only
            loadStoryboard();
        } else {
            setupPoints();
        }
        applyChatMode();
        start();
        App.uiDelayed(tickInfo, 500);
    }

    // ---- Playback ----

    private void setupPlayer() {
        // OkHttp keeps connections to Twitch's video servers open and reuses them (HTTP/2), which
        // saves a TLS handshake per request on this slow CPU. Same pool as the rest of the app,
        // but no disk cache: video segments must not fill it.
        okhttp3.OkHttpClient videoClient = App.http().newBuilder().cache(null)
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS).build();
        androidx.media3.datasource.okhttp.OkHttpDataSource.Factory http =
                new androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(videoClient)
                        .setUserAgent(Twitch.TV_UA);
        adSource = new AdWatchDataSource.Factory(http, st -> App.ui(() -> onAdState(st)));
        sourceFactory = new HlsMediaSource.Factory(adSource).setAllowChunklessPreparation(true);
        // Calmer quality switching: go up only after 20 s of steady bandwidth, keep a 40% margin so a stream on the edge does not flap.
        androidx.media3.exoplayer.trackselection.DefaultTrackSelector selector =
                new androidx.media3.exoplayer.trackselection.DefaultTrackSelector(this,
                        new androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection.Factory(
                                20_000, 25_000, 25_000, 0.6f));
        player = new ExoPlayer.Builder(this)
                .setTrackSelector(selector)
                // Start near 720p instead of 480p; sticky Auto then settles on the right level.
                .setBandwidthMeter(new androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.Builder(this)
                        .setInitialBitrateEstimate(7_000_000).build())
                .setLoadControl(new androidx.media3.exoplayer.DefaultLoadControl.Builder()
                        .setBufferDurationsMs(15_000, 40_000, 1_500, 3_000)
                        .build())
                .build();
        player.addAnalyticsListener(new Diagnostics());
        playerView.setPlayer(player);
        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int state) {
                loading.setVisibility(state == Player.STATE_BUFFERING ? View.VISIBLE : View.GONE);
                if (state == Player.STATE_READY) {
                    mark("ready");
                    retries = 0;
                    if (!wasReady && Prefs.quality() == 0) {
                        App.cancelUi(autoPick);
                        App.uiDelayed(autoPick, 10_000);
                    }
                    wasReady = true;
                }
                if (state == Player.STATE_BUFFERING && wasReady && autoQuality != null
                        && System.currentTimeMillis() - lastQualityChange > 8000
                        && System.currentTimeMillis() - lastSeekAt > 10_000) stepDown(); // a switch or a seek rebuffers by itself
                if (state == Player.STATE_ENDED && isVod) {
                    Prefs.setVodPosition(vodId, 0);
                    finish();
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException e) {
                if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    player.seekToDefaultPosition();
                    player.prepare();
                    return;
                }
                if (retries++ < 3) {
                    showToast("Playback hiccup, reconnecting…");
                    App.uiDelayed(() -> { if (!isFinishing()) start(); }, 2000L * retries);
                } else {
                    showToast("Couldn't play this: " + e.getErrorCodeName());
                }
            }

            @Override
            public void onTracksChanged(@NonNull Tracks tracks) {
                if (!qualityApplied && Prefs.quality() > 0) {
                    qualityApplied = true;
                    List<Quality> qs = qualities();
                    for (Quality q : qs) {
                        if (q.height == Prefs.quality()) { applyQuality(q); break; }
                    }
                }
            }
        });
    }

    static long t0;
    static void mark(String what) { android.util.Log.i("LurkTime", (System.currentTimeMillis() - t0) + " ms  " + what); }

    /** Opens the TLS connection while the token is still being fetched. */
    private static void preconnect(String url) {
        App.http().newCall(new okhttp3.Request.Builder().url(url).head().build()).enqueue(new okhttp3.Callback() {
            @Override public void onFailure(@androidx.annotation.NonNull okhttp3.Call c, @androidx.annotation.NonNull java.io.IOException e) {}
            @Override public void onResponse(@androidx.annotation.NonNull okhttp3.Call c, @androidx.annotation.NonNull okhttp3.Response r) { r.close(); }
        });
    }

    private void start() {
        t0 = System.currentTimeMillis();
        if (!isVod) preconnect("https://usher.ttvnw.net/");
        AdWatchDataSource.resetLog();
        mark("start");
        swapNoted = false;
        loading.setVisibility(View.VISIBLE);
        App.bg(() -> {
            try {
                if (isVod) {
                    String url = Playback.vodUrl(vodId);
                    App.ui(() -> {
                        play(url);
                        long pos = Prefs.vodPosition(vodId);
                        if (pos > 0) player.seekTo(pos);
                    });
                } else {
                    Object[] r = Playback.pickLive(login, -1);
                    mark("playlist url");
                    AdSwapper swapper = new AdSwapper(login);
                    swapper.warmUp();
                    App.ui(() -> {
                        candidate = (int) r[1];
                        adSource.swapper = swapper;
                        play((String) r[0]);
                    });
                }
            } catch (IOException e) {
                App.ui(() -> {
                    loading.setVisibility(View.GONE);
                    showToast(e.getMessage());
                });
            }
        });
    }

    private void play(String url) {
        if (isFinishing()) return;
        // Sit 10 s behind live (Twitch's own player is closer, but this TV's Wi-Fi needs the cushion).
        MediaItem item = new MediaItem.Builder().setUri(url)
                .setLiveConfiguration(new MediaItem.LiveConfiguration.Builder()
                        .setTargetOffsetMs(10_000).setMinOffsetMs(6_000).setMaxOffsetMs(30_000).build())
                .build();
        lastQualityChange = System.currentTimeMillis();
        player.setMediaSource(sourceFactory.createMediaSource(item));
        player.prepare();
        player.play();
    }

    // ---- Ads ----

    /**
     * Called for every media playlist load. SWAPPED: the ad was replaced by a backup copy, so
     * nothing is hidden. COVERED: no ad-free copy, so the ad plays hidden and muted. The cover
     * comes and goes when the buffered video reaches the change, not when the playlist does.
     */
    private void onAdState(AdSwapper.State st) {
        if (isVod || isFinishing()) return;
        if (st == AdSwapper.State.SWAPPED && !swapNoted) {
            swapNoted = true;
            showToast("Ad break skipped");
        }
        boolean has = st == AdSwapper.State.COVERED;
        long buffered = Math.min(8000, Math.max(0, player.getBufferedPosition() - player.getCurrentPosition()));
        if (has && !adBreak) {
            adBreak = true;
            adNote.setText("No ad-free copy right now. The stream comes back after the break.");
            App.cancelUi(hideCover);
            App.uiDelayed(showCover, buffered);
        } else if (!has && adBreak) {
            adBreak = false;
            App.cancelUi(showCover);
            App.uiDelayed(hideCover, buffered);
        }
    }

    private void showAdCover() {
        if (!Prefs.adBlock()) return;
        adCover.setVisibility(View.VISIBLE);
        player.setVolume(0f);
    }

    private void hideAdCover() {
        adCover.setVisibility(View.GONE);
        player.setVolume(1f);
    }

    // ---- Chat ----

    private void setupChat() {
        LinearLayoutManager lm = new LinearLayoutManager(this);
        lm.setStackFromEnd(true);
        chatList.setLayoutManager(lm);
        chatList.setItemAnimator(null);
        chatAdapter = new ChatAdapter(chatList, emotes);
        chatList.setAdapter(chatAdapter);
        App.bg(() -> {
            String id = channelId;
            if (id == null || id.isEmpty()) {
                try {
                    Twitch.Channel c = Twitch.channel(login);
                    if (c != null) id = c.id;
                } catch (IOException ignored) {
                }
            }
            String fid = id;
            emotes.load(fid);
            App.ui(() -> {
                if (isFinishing()) return;
                channelId = fid;
                if (isVod) {
                    // A past broadcast replays its own chat, in step with the video.
                    vodChat = new VodChat(vodId, () -> player.getCurrentPosition(), new VodChat.Listener() {
                        @Override public void onChat(ChatClient.Msg m) { chatAdapter.add(m); }
                        @Override public void onReset() { chatAdapter.clear(null, null); }
                    });
                    vodChat.start();
                    return;
                }
                chat = new ChatClient(login, new ChatClient.Listener() {
                    @Override public void onChat(ChatClient.Msg m) { chatAdapter.add(m); }
                    @Override public void onClear(String u, String m) { chatAdapter.clear(u, m); }
                    @Override public void onStatus(String text) { chatAdapter.status(text); }
                });
                chat.connect();
            });
        });
    }

    private void applyChatMode() {
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        chatWidth = sw * Prefs.chatWidth() / 100;
        FrameLayout.LayoutParams cp = (FrameLayout.LayoutParams) chatPanel.getLayoutParams();
        cp.width = chatWidth;
        cp.height = chatMode == Prefs.CHAT_OVERLAY ? sh * Prefs.chatHeight() / 100 : ViewGroup.LayoutParams.MATCH_PARENT;
        cp.gravity = Gravity.END | Gravity.BOTTOM;
        chatPanel.setLayoutParams(cp);
        FrameLayout.LayoutParams pv = (FrameLayout.LayoutParams) playerView.getLayoutParams();
        FrameLayout.LayoutParams ip = (FrameLayout.LayoutParams) info.getLayoutParams();
        FrameLayout.LayoutParams ac = (FrameLayout.LayoutParams) adCover.getLayoutParams();
        int side = chatMode == Prefs.CHAT_SIDE ? chatWidth : 0;
        pv.setMarginEnd(side);
        ac.setMarginEnd(side);
        ip.setMarginEnd(chatMode == Prefs.CHAT_OFF ? 0 : chatWidth);
        playerView.setLayoutParams(pv);
        adCover.setLayoutParams(ac);
        info.setLayoutParams(ip);
        chatPanel.setVisibility(chatMode == Prefs.CHAT_OFF ? View.GONE : View.VISIBLE);
        if (chatMode == Prefs.CHAT_SIDE) {
            chatPanel.setBackgroundColor(getColor(R.color.panel));
        } else {
            int a = Math.round(255 * Prefs.chatOpacity() / 100f);
            chatPanel.setBackgroundColor(Color.argb(a, 0x0E, 0x0E, 0x10));
        }
    }

    // ---- Channel points ----

    private void setupPoints() {
        pointsBar.setVisibility(View.VISIBLE);
        pointsNote.setVisibility(View.GONE);
        if (!Prefs.loggedIn()) {
            points.setTypeface(null, android.graphics.Typeface.NORMAL);
            points.setTextColor(getColor(R.color.text_dim));
            points.setText("Sign in to earn points");
            return;
        }
        points.setText("…");
        pointsWorker = new Points(login, new Points.Listener() {
            @Override public void onBalance(int balance) {
                points.setText(NumberFormat.getIntegerInstance().format(balance));
            }

            @Override public void onClaimed(int gained, int balance) {
                points.setText(NumberFormat.getIntegerInstance().format(balance));
                if (gained <= 0) return;
                pointsNote.setText("+" + gained);
                pointsNote.setAlpha(0f);
                pointsNote.setVisibility(View.VISIBLE);
                pointsNote.animate().alpha(1f).setDuration(250).start();
                App.uiDelayed(() -> pointsNote.animate().alpha(0f).setDuration(600)
                        .withEndAction(() -> pointsNote.setVisibility(View.GONE)).start(), 6000);
            }
        });
        pointsWorker.start();
    }

    // ---- Info bar and seek ----

    private void showInfo() {
        infoTitle.setText(Emojis.of(title));
        if (isVod) {
            infoSub.setText(name);
        } else {
            StringBuilder s = new StringBuilder(name == null ? login : name);
            if (game != null && !game.isEmpty()) s.append(" · ").append(game);
            if (viewers > 0) s.append(" · ").append(Util.count(viewers)).append(" watching");
            s.append(" · ").append(qualityLabel());
            infoSub.setText(s);
        }
        info.setVisibility(View.VISIBLE);
        updateSeek();
        App.cancelUi(hideInfo);
        if (!isVod || player.isPlaying()) App.uiDelayed(hideInfo, 5000);
    }

    private void updateSeek() {
        if (!isVod) return;
        long dur = player.getDuration();
        if (dur == C.TIME_UNSET) dur = getIntent().getIntExtra("length", 0) * 1000L;
        long pos = pendingSeek >= 0 ? pendingSeek : player.getCurrentPosition();
        seekBar.set(dur, pos, player.getBufferedPosition());
        time.setText(Util.clock(pos) + "  /  " + Util.clock(dur));
        if (pendingSeek >= 0) {
            previewLane.setVisibility(View.VISIBLE);
            long delta = pendingSeek - player.getCurrentPosition();
            previewTime.setText(Util.clock(pendingSeek) + "   " + (delta >= 0 ? "+" : "−") + Util.clock(Math.abs(delta)));
            Bitmap frame = storyboard == null ? null : storyboard.frameAt(pendingSeek);
            previewImg.setImageBitmap(frame);
            seekBar.post(() -> {
                float x = seekBar.getLeft() + seekBar.knobX() - preview.getWidth() / 2f;
                x = Math.max(0, Math.min(x, previewLane.getWidth() - preview.getWidth()));
                preview.setTranslationX(x);
            });
        } else {
            previewLane.setVisibility(View.GONE);
        }
    }

    /** The VOD's length: from the player once it knows, else from the VOD list. */
    private long vodDuration() {
        long dur = player.getDuration();
        return dur != C.TIME_UNSET ? dur : getIntent().getIntExtra("length", 0) * 1000L;
    }

    private void seekStep(int dir, int repeat) {
        long dur = vodDuration();
        if (dur <= 0) return;
        long step = repeat < 4 ? 10_000 : repeat < 12 ? 30_000 : repeat < 24 ? 60_000 : 300_000;
        long base = pendingSeek >= 0 ? pendingSeek : player.getCurrentPosition();
        pendingSeek = Math.max(0, Math.min(dur - 1000, base + dir * step));
        App.cancelUi(commitSeek);
        App.cancelUi(autoPick);
        App.uiDelayed(commitSeek, 700);
        showInfo();
    }

    private void commitSeek() {
        if (pendingSeek < 0) return;
        lastSeekAt = System.currentTimeMillis();
        player.seekTo(pendingSeek);
        pendingSeek = -1;
        updateSeek();
        showInfo();
    }

    /** Twitch's seek-preview sprite sheets for a VOD. */
    private static final class Storyboard {
        List<String> images = new ArrayList<>();
        int width, height, cols, rows, count;
        double interval;
        final Map<Integer, Bitmap> sheets = new HashMap<>();
        /** Called on the UI thread when a sheet arrives, so a waiting preview fills in. */
        Runnable onLoaded;

        /** Starts loading the sheet that covers {@code ms}, if it is not loaded or loading. */
        void prefetch(long ms) {
            if (interval <= 0 || cols == 0 || rows == 0) return;
            int idx = (int) Math.min(count - 1, (ms / 1000.0) / interval);
            load(idx / (cols * rows));
        }

        private void load(int sheet) {
            if (sheets.containsKey(sheet) || sheet >= images.size()) return;
            // Keep at most three sheets: each is a large image and the TV has little memory.
            while (sheets.size() >= 3) {
                Integer far = null;
                for (Integer k : sheets.keySet()) if (far == null || Math.abs(k - sheet) > Math.abs(far - sheet)) far = k;
                Bitmap old = sheets.remove(far);
                if (old != null) old.recycle();
            }
            sheets.put(sheet, null);
            String url = images.get(sheet);
            App.bg(() -> {
                try {
                    byte[] bytes = Images.fetch(url);
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inPreferredConfig = Bitmap.Config.RGB_565;
                    Bitmap bm = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
                    App.ui(() -> {
                        if (!sheets.containsKey(sheet)) { if (bm != null) bm.recycle(); return; }
                        sheets.put(sheet, bm);
                        if (onLoaded != null) onLoaded.run();
                    });
                } catch (IOException ignored) {
                    App.ui(() -> sheets.remove(sheet));
                }
            });
        }

        Bitmap frameAt(long ms) {
            if (interval <= 0 || cols == 0 || rows == 0) return null;
            int idx = (int) Math.min(count - 1, (ms / 1000.0) / interval);
            int perSheet = cols * rows;
            int sheet = idx / perSheet, cell = idx % perSheet;
            Bitmap b = sheets.get(sheet);
            if (b == null) {
                load(sheet);
                return null;
            }
            int x = (cell % cols) * width, y = (cell / cols) * height;
            if (x + width > b.getWidth() || y + height > b.getHeight()) return null;
            return Bitmap.createBitmap(b, x, y, width, height);
        }
    }

    private void loadStoryboard() {
        App.bg(() -> {
            try {
                JSONObject d = Twitch.gql("query($id: ID!) { video(id: $id) { seekPreviewsURL } }",
                        new JSONObject().put("id", vodId), false);
                JSONObject v = d.optJSONObject("video");
                String url = v == null ? null : v.optString("seekPreviewsURL", null);
                if (url == null || url.isEmpty()) return;
                JSONArray arr = new JSONArray(new String(Images.fetch(url)));
                JSONObject pick = null;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    if (pick == null || "high".equals(o.optString("quality"))) pick = o;
                }
                if (pick == null) return;
                Storyboard s = new Storyboard();
                s.width = pick.optInt("width");
                s.height = pick.optInt("height");
                s.cols = pick.optInt("cols");
                s.rows = pick.optInt("rows");
                s.count = pick.optInt("count");
                s.interval = pick.optDouble("interval");
                String base = url.substring(0, url.lastIndexOf('/') + 1);
                JSONArray imgs = pick.optJSONArray("images");
                for (int i = 0; imgs != null && i < imgs.length(); i++) s.images.add(base + imgs.getString(i));
                android.util.Log.i("LurkDiag", "storyboard " + s.images.size() + " sheets, " + s.cols + "x" + s.rows + " every " + s.interval + " s");
                App.ui(() -> {
                    s.onLoaded = this::updateSeek;
                    storyboard = s;
                    s.prefetch(player.getCurrentPosition());
                });
            } catch (IOException | JSONException e) {
                android.util.Log.w("LurkDiag", "storyboard failed: " + e);
            }
        });
    }

    // ---- Quality ----

    private static final class Quality {
        androidx.media3.common.TrackGroup group;
        int index, height, bitrate;
        String label;
    }

    private List<Quality> qualities() {
        List<Quality> out = new ArrayList<>();
        for (Tracks.Group g : player.getCurrentTracks().getGroups()) {
            if (g.getType() != C.TRACK_TYPE_VIDEO) continue;
            for (int i = 0; i < g.length; i++) {
                Format f = g.getTrackFormat(i);
                if (f.height <= 0) continue;
                Quality q = new Quality();
                q.group = g.getMediaTrackGroup();
                q.index = i;
                q.height = f.height;
                q.bitrate = f.bitrate > 0 ? f.bitrate : f.averageBitrate;
                q.label = f.height + "p" + (f.frameRate >= 49 ? "60" : "");
                out.add(q);
            }
        }
        out.sort((a, b) -> b.height - a.height);
        return out;
    }

    private String qualityLabel() {
        if (autoQuality != null) return "Auto (" + autoQuality.label + ")";
        Quality q = currentQuality();
        return q == null ? "Auto" : q.label;
    }

    private Quality currentQuality() {
        Map<androidx.media3.common.TrackGroup, TrackSelectionOverride> o = player.getTrackSelectionParameters().overrides;
        for (Quality q : qualities()) {
            TrackSelectionOverride ov = o.get(q.group);
            if (ov != null && ov.trackIndices.contains(q.index)) return q;
        }
        return null;
    }

    private void applyQuality(Quality q) {
        autoQuality = null;
        if (q == null) {
            player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO).build());
            Prefs.setQuality(0);
            App.cancelUi(autoPick);
            App.uiDelayed(autoPick, 10_000);
        } else {
            lastQualityChange = System.currentTimeMillis();
            player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                    .setOverrideForType(new TrackSelectionOverride(q.group, q.index)).build());
            Prefs.setQuality(q.height);
        }
    }

    /** Picks the best quality the measured bandwidth carries with 40% headroom, and holds it. */
    private void autoPick() {
        if (Prefs.quality() != 0 || isFinishing()) return;
        List<Quality> qs = qualities();
        if (qs.isEmpty() || Diagnostics.bitrate <= 0) return;
        long budget = (long) (Diagnostics.bitrate * 0.6);
        Quality pick = qs.get(qs.size() - 1);
        for (Quality q : qs) {
            if (q.bitrate > 0 && q.bitrate <= budget) { pick = q; break; }
        }
        setAuto(pick);
    }

    /** A stall while on sticky Auto: one step down. */
    private void stepDown() {
        List<Quality> qs = qualities();
        Quality cur = findSame(qs, autoQuality);
        int i = cur == null ? -1 : qs.indexOf(cur);
        if (i >= 0 && i + 1 < qs.size()) {
            setAuto(qs.get(i + 1));
            android.util.Log.i("LurkDiag", "stalled, auto -> " + autoQuality.label);
        }
    }

    private void setAuto(Quality q) {
        if (autoQuality != null && findSame(qualities(), autoQuality) != null
                && autoQuality.group == q.group && autoQuality.index == q.index) return;
        autoQuality = q;
        lastQualityChange = System.currentTimeMillis();
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setOverrideForType(new TrackSelectionOverride(q.group, q.index)).build());
        android.util.Log.i(Diagnostics.TAG, "sticky auto -> " + q.label + " (budget "
                + (Diagnostics.bitrate * 6 / 10000) + " kbps)");
    }

    private void cycleQuality() {
        List<Quality> qs = qualities();
        if (qs.isEmpty()) return;
        Quality cur = autoQuality != null ? null : currentQuality();
        int i = cur == null ? -1 : qs.indexOf(findSame(qs, cur));
        Quality next = i + 1 < qs.size() ? qs.get(i + 1) : null; // past the last one wraps to Auto
        applyQuality(next);
    }

    private static Quality findSame(List<Quality> qs, Quality q) {
        for (Quality x : qs) if (x.group == q.group && x.index == q.index) return x;
        return null;
    }

    // ---- Menu ----

    private boolean menuOpen() { return menu.getVisibility() == View.VISIBLE; }

    private void openMenu() {
        info.setVisibility(View.GONE);
        buildMenu(0);
        menu.setVisibility(View.VISIBLE);
    }

    private void closeMenu() {
        menu.setVisibility(View.GONE);
        menu.removeAllViews();
    }

    private void buildMenu(int focus) {
        menu.removeAllViews();
        menuRow("Chat", new String[]{"Off", "Overlay", "Side panel"}[chatMode], () -> {
            chatMode = (chatMode + 1) % 3;
            Prefs.setChatMode(chatMode);
            applyChatMode();
        });
        menuRow("Quality", qualityLabel(), this::cycleQuality);
        menuRow("Chat width", Prefs.chatWidth() + "%", () -> {
                Prefs.setChatWidth(Prefs.next(Prefs.chatWidth(), Prefs.WIDTHS));
                applyChatMode();
            });
        if (chatMode == Prefs.CHAT_OVERLAY) {
            menuRow("Chat height", Prefs.chatHeight() == 100 ? "Full" : Prefs.chatHeight() + "%", () -> {
                Prefs.setChatHeight(Prefs.next(Prefs.chatHeight(), Prefs.HEIGHTS));
                applyChatMode();
            });
        }
        menuRow("Chat opacity", Prefs.chatOpacity() + "%", () -> {
            Prefs.setChatOpacity(Prefs.chatOpacity() >= 100 ? 20 : Prefs.chatOpacity() + 20);
            applyChatMode();
        });
        menuRow("Chat text size", new String[]{"Small", "Medium", "Large"}[Prefs.chatSize()], () -> {
            Prefs.setChatSize((Prefs.chatSize() + 1) % 3);
            chatAdapter.applySize();
        });
        if (!isVod) {
            menuRow("Past broadcasts", "›", () -> {
                closeMenu();
                startActivity(ChannelActivity.intent(this, login, name));
            });
            menuRow("Reload stream", "", () -> {
                closeMenu();
                start();
            });
        } else {
            menuRow("Restart from the beginning", "", () -> {
                closeMenu();
                player.seekTo(0);
            });
        }
        menuRow("Close player", "", this::finish);
        View f = menu.getChildAt(Math.min(focus, menu.getChildCount() - 1));
        if (f != null) f.requestFocus();
    }

    private void menuRow(String label, String value, Runnable action) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setBackgroundResource(R.drawable.menu_item_bg);
        r.setFocusable(true);
        r.setClickable(true);
        int p = Util.dp(this, 12);
        r.setPadding(p, Util.dp(this, 10), p, Util.dp(this, 10));
        TextView a = new TextView(this);
        a.setText(label);
        a.setTextSize(17);
        a.setTextColor(getColor(R.color.text));
        TextView b = new TextView(this);
        b.setText(value);
        b.setTextSize(15);
        b.setTextColor(getColor(R.color.text_dim));
        r.addView(a, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(b);
        int index = menu.getChildCount();
        r.setOnFocusChangeListener((v, f) -> b.setTextColor(getColor(f ? R.color.text : R.color.text_dim)));
        r.setOnClickListener(v -> {
            action.run();
            if (menuOpen()) buildMenu(index);
        });
        menu.addView(r);
    }

    // ---- Keys ----

    /**
     * The D-pad drives the player, not focus: without this a focusable view (the chat list)
     * would take Left/Right for focus movement and seeking would do nothing.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        boolean dpad = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN;
        if (dpad && !menuOpen()) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) onKeyDown(code, e);
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (menuOpen()) {
            if (code == KeyEvent.KEYCODE_MENU) { closeMenu(); return true; }
            return super.onKeyDown(code, e);
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (e.getRepeatCount() == 0) {
                    longPress = false;
                    e.startTracking();
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
                openMenu();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (isVod) seekStep(-1, e.getRepeatCount()); else showInfo();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (isVod) seekStep(1, e.getRepeatCount()); else showInfo();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_INFO:
                showInfo();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                togglePause();
                return true;
            default:
                return super.onKeyDown(code, e);
        }
    }

    @Override
    public boolean onKeyLongPress(int code, KeyEvent e) {
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
            longPress = true;
            openMenu();
            return true;
        }
        return super.onKeyLongPress(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        if ((code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) && !menuOpen()) {
            if (longPress) { longPress = false; return true; }
            if (e.isTracking() && !e.isCanceled()) {
                if (isVod) togglePause();
                else if (info.getVisibility() == View.VISIBLE) info.setVisibility(View.GONE);
                else showInfo();
            }
            return true;
        }
        if (longPress && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
            longPress = false;
            return true; // the release after a long press must not click the first menu row
        }
        return super.onKeyUp(code, e);
    }

    private void togglePause() {
        if (!isVod) { showInfo(); return; }
        if (player.isPlaying()) player.pause(); else player.play();
        showInfo();
    }

    @Override
    public void onBackPressed() {
        if (menuOpen()) { closeMenu(); return; }
        if (pendingSeek >= 0) { pendingSeek = -1; updateSeek(); return; }
        if (info.getVisibility() == View.VISIBLE) { info.setVisibility(View.GONE); return; }
        super.onBackPressed();
    }

    // ---- Misc ----

    private void showToast(String text) {
        toast.setText(text);
        toast.setVisibility(View.VISIBLE);
        App.cancelUi(hideToast);
        App.uiDelayed(hideToast, 4000);
    }

    private void savePosition() {
        if (!isVod || player == null) return;
        long pos = player.getCurrentPosition();
        long dur = player.getDuration();
        if (dur != C.TIME_UNSET && pos > dur - 30_000) pos = 0; // finished: start over next time
        Prefs.setVodPosition(vodId, pos);
    }

    @Override
    protected void onStop() {
        super.onStop();
        stopped = true;
        savePosition();
        if (isVod) player.pause(); else player.stop();
        if (pointsWorker != null) pointsWorker.stop();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!stopped) return;
        stopped = false;
        if (isVod) player.play(); else start();
        if (pointsWorker != null) pointsWorker.start();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        App.cancelUi(tickInfo);
        App.cancelUi(commitSeek);
        App.cancelUi(autoPick);
        App.cancelUi(showCover);
        App.cancelUi(hideCover);
        if (chat != null) chat.close();
        if (vodChat != null) vodChat.stop();
        if (pointsWorker != null) pointsWorker.stop();
        Images.setAnimationHost(null);
        player.release();
    }
}
