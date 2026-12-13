package tv.lurk;

import android.util.Log;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replaces a live stream's ad-break playlists with the same rendition from an ad-free backup copy,
 * the way the VAFT script and XtraATV do.
 *
 * Every player type's copy of a live stream numbers its segments the same way (same
 * EXT-X-MEDIA-SEQUENCE for the same moment), so the player can be handed a backup copy's media
 * playlist in place of the main one and carry on without restarting. Once an ad has been dodged the
 * backup stays in use for the session, so the timeline never jumps back and forth.
 *
 * All methods run on the player's loader threads; state is guarded by {@code this}.
 */
final class AdSwapper {
    private static final String TAG = "LurkAds";
    /** Anonymous backup copies, best first: full-quality ones, then the 360p-only ones. */
    private static final String[][] BACKUPS = {
            {"embed", "web"}, {"popout", "web"}, {"site", "ios"}, {"autoplay", "android"}, {"picture-by-picture", "web"},
    };
    /** Usher tokens last about 20 minutes; refresh well before that. */
    private static final long MASTER_TTL_MS = 8 * 60_000;
    private static final Pattern VIDEO = Pattern.compile("VIDEO=\"([^\"]+)\"");
    private static final Pattern RES = Pattern.compile("RESOLUTION=\\d+x(\\d+)");
    private static final Pattern DISC = Pattern.compile("#EXT-X-DISCONTINUITY-SEQUENCE:(\\d+)");

    enum State { CLEAN, SWAPPED, COVERED }

    private final String login;
    /** Main media playlist URL to its rendition name, such as 720p60. */
    private final Map<String, String> mainRenditions = new HashMap<>();
    private final Map<String, Integer> renditionHeight = new HashMap<>();
    /** Per backup: rendition name to media playlist URL, and when that was fetched. */
    private final Map<String, String>[] backupRenditions;
    private final long[] backupFetched;
    /** The backup in use, or -1 while playing the main copy. */
    private int active = -1;
    private int mainDisc, discOffset;
    /** Test switch: adb shell run-as tv.lurk touch files/fakeads makes the main copy "have an ad" 20 s in. */
    private final boolean fakeAds = new java.io.File(App.get().getFilesDir(), "fakeads").exists();
    private final long created = System.currentTimeMillis();

    @SuppressWarnings("unchecked")
    AdSwapper(String login) {
        this.login = login;
        backupRenditions = new Map[BACKUPS.length];
        backupFetched = new long[BACKUPS.length];
    }

    /** Fetches the first backup's playlist ahead of time so the first swap is quick. */
    void warmUp() {
        App.bg(() -> {
            try {
                backup(0);
            } catch (IOException e) {
                Log.w(TAG, "warm-up failed: " + e.getMessage());
            }
        });
    }

    /** Learns which media playlist URL is which rendition from the main master playlist. */
    synchronized void onMaster(String text) {
        parseMaster(text, mainRenditions);
    }

    synchronized boolean isMainMedia(String url) { return mainRenditions.containsKey(url); }

    /** While a backup is in use, the main copy is not fetched at all. */
    synchronized boolean usingBackup() { return active >= 0; }

    /**
     * Returns the playlist to give the player for a request of {@code mainUrl}. {@code mainText} is
     * the main copy's playlist, or null if it was not fetched because a backup is in use.
     */
    synchronized Result serve(String mainUrl, String mainText, Fetcher fetcher) throws IOException {
        String rendition = mainRenditions.get(mainUrl);
        if (active < 0) {
            if (mainText == null) mainText = fetcher.fetch(mainUrl);
            Matcher d = DISC.matcher(mainText);
            if (d.find()) mainDisc = Integer.parseInt(d.group(1));
            boolean ads = Playback.containsAds(mainText)
                    || (fakeAds && System.currentTimeMillis() - created > 20_000);
            if (!ads || !Prefs.adBlock()) {
                Log.d(TAG, "serve main " + window(mainText));
                return new Result(mainText, ads ? State.COVERED : State.CLEAN);
            }
            Log.i(TAG, "ad break on main copy (" + rendition + "), looking for a backup");
        }
        for (int i = Math.max(active, 0); i < BACKUPS.length; i++) {
            try {
                String url = backupUrl(i, rendition);
                if (url == null) continue;
                String text = fetcher.fetch(url);
                if (Playback.containsAds(text)) {
                    Log.i(TAG, BACKUPS[i][0] + "/" + BACKUPS[i][1] + " has ads too");
                    continue;
                }
                if (i != active) {
                    Matcher d = DISC.matcher(text);
                    int disc = d.find() ? Integer.parseInt(d.group(1)) : 0;
                    discOffset = mainDisc - disc;
                    Log.i(TAG, "swapped to " + BACKUPS[i][0] + "/" + BACKUPS[i][1] + " for " + rendition);
                    active = i;
                }
                String out = alignDiscontinuity(text);
                Log.d(TAG, "serve " + BACKUPS[i][0] + " " + window(out));
                return new Result(out, State.SWAPPED);
            } catch (IOException e) {
                Log.w(TAG, BACKUPS[i][0] + " failed: " + e.getMessage());
                backupFetched[i] = 0; // fetch a fresh token next time
            }
        }
        // Every copy has the ad: play the main one under the cover. Stay on it from now on.
        active = -1;
        if (mainText == null) mainText = fetcher.fetch(mainUrl);
        Log.i(TAG, "no ad-free copy, covering the break");
        return new Result(mainText, State.COVERED);
    }

    private static final Pattern SEQ = Pattern.compile("#EXT-X-MEDIA-SEQUENCE:(\\d+)");

    /** For logs: first and last segment number, segment count, discontinuity sequence. */
    static String window(String text) {
        Matcher m = SEQ.matcher(text);
        int first = m.find() ? Integer.parseInt(m.group(1)) : -1;
        int n = 0;
        for (String l : text.split("\n")) if (l.startsWith("#EXTINF")) n++;
        Matcher d = DISC.matcher(text);
        return "seq " + first + ".." + (first + n - 1) + " disc " + (d.find() ? d.group(1) : "-")
                + (text.contains("#EXT-X-ENDLIST") ? " ENDLIST" : "");
    }

    /** Keeps EXT-X-DISCONTINUITY-SEQUENCE continuous with what the player saw from the main copy. */
    private String alignDiscontinuity(String text) {
        if (discOffset == 0) return text;
        Matcher d = DISC.matcher(text);
        if (!d.find()) return text;
        int v = Integer.parseInt(d.group(1)) + discOffset;
        return text.substring(0, d.start(1)) + Math.max(0, v) + text.substring(d.end(1));
    }

    /** The backup's media playlist URL for the rendition, or the closest one not above it. */
    private String backupUrl(int i, String rendition) throws IOException {
        Map<String, String> r = backup(i);
        if (rendition != null && r.containsKey(rendition)) return r.get(rendition);
        int want = rendition == null ? 720 : height(rendition);
        String best = null;
        int bestH = -1;
        for (Map.Entry<String, String> e : r.entrySet()) {
            int h = height(e.getKey());
            if (h <= want && h > bestH) { best = e.getValue(); bestH = h; }
        }
        if (best == null && !r.isEmpty()) best = r.values().iterator().next();
        return best;
    }

    private int height(String rendition) {
        Integer h = renditionHeight.get(rendition);
        if (h != null) return h;
        Matcher m = Pattern.compile("(\\d+)p").matcher(rendition);
        if (m.find()) return Integer.parseInt(m.group(1));
        return "chunked".equals(rendition) ? 1080 : 0;
    }

    private Map<String, String> backup(int i) throws IOException {
        long now = System.currentTimeMillis();
        if (backupRenditions[i] != null && now - backupFetched[i] < MASTER_TTL_MS) return backupRenditions[i];
        String master = Playback.fetch(Playback.liveUrl(login, BACKUPS[i][0], BACKUPS[i][1], false));
        Map<String, String> r = new HashMap<>();
        parseMaster(master, r);
        // parseMaster maps url -> name; invert for lookups by name.
        Map<String, String> byName = new HashMap<>();
        for (Map.Entry<String, String> e : r.entrySet()) byName.put(e.getValue(), e.getKey());
        backupRenditions[i] = byName;
        backupFetched[i] = now;
        return byName;
    }

    private void parseMaster(String text, Map<String, String> urlToName) {
        String[] lines = text.split("\n");
        for (int i = 0; i < lines.length - 1; i++) {
            String l = lines[i];
            if (!l.startsWith("#EXT-X-STREAM-INF")) continue;
            String url = lines[i + 1].trim();
            Matcher v = VIDEO.matcher(l);
            String name = v.find() ? v.group(1) : url;
            urlToName.put(url, name);
            Matcher r = RES.matcher(l);
            if (r.find()) renditionHeight.put(name, Integer.parseInt(r.group(1)));
        }
    }

    interface Fetcher { String fetch(String url) throws IOException; }

    static final class Result {
        final String text;
        final State state;
        Result(String text, State state) { this.text = text; this.state = state; }
    }
}
