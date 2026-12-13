package tv.lurk;

import android.net.Uri;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Random;

import okhttp3.Request;
import okhttp3.Response;

/**
 * Builds the HLS playlist URL for a live channel or a VOD, and does the ad avoidance.
 *
 * Twitch stitches ads into the stream itself, so there is nothing to block in the usual sense.
 * What works instead:
 *   1. A playlist proxy in a country without Twitch ads (optional setting, off by default).
 *   2. Asking for the stream as several player types and taking the first one whose playlist
 *      carries no ad segments (avoids most pre-rolls).
 *   3. During a mid-roll, the player hides and mutes the ad and tries this again (PlayerActivity).
 */
public final class Playback {
    /** Player types to try, in order. "site" is what the website uses. */
    static final String[][] CANDIDATES = {
            {"site", "web"}, {"embed", "web"}, {"popout", "web"}, {"autoplay", "android"}, {"site", "ios"},
    };

    private Playback() {}

    private static final String TOKEN_QUERY =
            "query($login: String!, $isLive: Boolean!, $vodID: ID!, $isVod: Boolean!, $playerType: String!, $platform: String!) {"
            + " streamPlaybackAccessToken(channelName: $login, params: {platform: $platform, playerBackend: \"mediaplayer\", playerType: $playerType}) @include(if: $isLive) { value signature }"
            + " videoPlaybackAccessToken(id: $vodID, params: {platform: $platform, playerBackend: \"mediaplayer\", playerType: $playerType}) @include(if: $isVod) { value signature } }";

    /** A master playlist URL for a live channel with one player type. */
    public static String liveUrl(String login, String playerType, String platform, boolean auth) throws IOException {
        try {
            JSONObject vars = new JSONObject().put("login", login).put("isLive", true).put("vodID", "")
                    .put("isVod", false).put("playerType", playerType).put("platform", platform);
            JSONObject t = Twitch.gql(TOKEN_QUERY, vars, auth).optJSONObject("streamPlaybackAccessToken");
            if (t == null) throw new IOException(login + " is offline.");
            return "https://usher.ttvnw.net/api/channel/hls/" + Uri.encode(login) + ".m3u8"
                    + params(t.optString("value"), t.optString("signature"));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    public static String vodUrl(String vodId) throws IOException {
        try {
            JSONObject vars = new JSONObject().put("login", "").put("isLive", false).put("vodID", vodId)
                    .put("isVod", true).put("playerType", "site").put("platform", "web");
            JSONObject t = Twitch.gql(TOKEN_QUERY, vars, true).optJSONObject("videoPlaybackAccessToken");
            if (t == null) throw new IOException("This video isn't available.");
            return "https://usher.ttvnw.net/vod/" + Uri.encode(vodId) + ".m3u8"
                    + params(t.optString("value"), t.optString("signature"));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    private static String params(String token, String sig) {
        return "?allow_source=true&fast_bread=true&playlist_include_framerate=true"
                + "&player_backend=mediaplayer&supported_codecs=avc1&p=" + new Random().nextInt(9_999_999)
                + "&sig=" + Uri.encode(sig) + "&token=" + Uri.encode(token);
    }

    /**
     * Picks the live URL to play. With ad avoidance on, tries each candidate player type and returns
     * the first whose playlist has no ads; {@code skip} candidates are not tried (used after a
     * mid-roll hit the one in use). Returns {url, candidateIndex}.
     */
    public static Object[] pickLive(String login, int skip) throws IOException {
        String proxy = Prefs.proxy();
        if (!proxy.isEmpty() && skip < 0) {
            return new Object[]{proxy.replace("{channel}", Uri.encode(login)), -1};
        }
        boolean signed = Prefs.loggedIn();
        String first = null;
        int firstIdx = 0;
        IOException last = null;
        for (int i = Math.max(0, skip + 1); i < CANDIDATES.length; i++) {
            try {
                // Only the website's own player type uses the login (Turbo and subs then see no ads).
                String url = liveUrl(login, CANDIDATES[i][0], CANDIDATES[i][1], signed && i == 0);
                if (first == null) { first = url; firstIdx = i; }
                // Ads are swapped out during playback (AdSwapper), so the first working copy will do;
                // checking each one for a pre-roll here only delayed the start by seconds.
                return new Object[]{url, i};
            } catch (IOException e) {
                last = e;
                if (e.getMessage() != null && e.getMessage().contains("offline")) throw e;
            }
        }
        if (first != null) return new Object[]{first, firstIdx};
        throw last != null ? last : new IOException("Couldn't load the stream.");
    }

    /** Fetches the master playlist, then the lowest rendition, and looks for ad markers. */
    static boolean hasAds(String masterUrl) {
        try {
            String master = fetch(masterUrl);
            String media = null;
            for (String line : master.split("\n")) {
                line = line.trim();
                if (line.startsWith("http")) media = line; // last one listed is the smallest
            }
            return media != null && containsAds(fetch(media));
        } catch (IOException e) {
            return false;
        }
    }

    public static boolean containsAds(String playlist) {
        return playlist.contains("stitched-ad") || playlist.contains("twitch-stitched")
                || playlist.contains(",Amazon") || playlist.contains("X-TV-TWITCH-AD");
    }

    static String fetch(String url) throws IOException {
        Request req = new Request.Builder().url(url).header("User-Agent", Twitch.TV_UA).build();
        try (Response r = App.http().newCall(req).execute()) {
            if (r.code() == 403 || r.code() == 404) throw new IOException("offline");
            if (!r.isSuccessful()) throw new IOException("HTTP " + r.code());
            return r.body() == null ? "" : r.body().string();
        }
    }
}
