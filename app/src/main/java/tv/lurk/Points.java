package tv.lurk;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.FormBody;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Channel points while watching live, like BetterTTV's auto-claim:
 *  - once a minute, reads the balance and claims the bonus chest if one is waiting;
 *  - once a minute, reports a "minute-watched" event, which is what earns watch-time points and
 *    makes the bonus chest appear (the official player does the same).
 * Needs a signed-in account. The persisted-query hashes below are Twitch's own and may change.
 */
final class Points {
    interface Listener {
        void onBalance(int balance);
        void onClaimed(int gained, int balance);
    }

    static final String HASH_CONTEXT = "1530a003a7d374b0380b79db0be0534f30ff46e61cffa2bc0e2468a909fbc024";
    static final String HASH_CLAIM = "46aaeebe02c99afdf4fc97c7c0cba964124bf6b0af229395f1f6d1feed05b3d0";
    static final String DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private final String login;
    private final Listener listener;
    private String channelId, broadcastId, spadeUrl;
    private volatile boolean running;
    private int lastBalance = -1;
    private final Runnable tick = this::tick;

    Points(String login, Listener l) {
        this.login = login;
        this.listener = l;
    }

    void start() {
        if (running) return;
        running = true;
        App.uiDelayed(tick, 2000);
    }

    void stop() {
        running = false;
        App.cancelUi(tick);
    }

    private void tick() {
        if (!running) return;
        App.bg(() -> {
            try {
                checkAndClaim();
            } catch (IOException | JSONException | RuntimeException e) {
                android.util.Log.w("LurkPoints", "points check failed", e);
            }
            try {
                minuteWatched();
            } catch (IOException | JSONException | RuntimeException e) {
                android.util.Log.w("LurkPoints", "minute-watched failed", e);
            }
            if (running) App.uiDelayed(tick, 60_000);
        });
    }

    private void checkAndClaim() throws IOException, JSONException {
        JSONObject d = Twitch.persisted("ChannelPointsContext", HASH_CONTEXT,
                new JSONObject().put("channelLogin", login), true);
        JSONObject ch = d.optJSONObject("community") == null ? null : d.optJSONObject("community").optJSONObject("channel");
        if (ch == null) return;
        channelId = ch.optString("id", channelId);
        JSONObject self = ch.optJSONObject("self");
        JSONObject cp = self == null ? null : self.optJSONObject("communityPoints");
        if (cp == null) return;
        int balance = cp.optInt("balance", -1);
        if (balance >= 0) {
            lastBalance = balance;
            App.ui(() -> listener.onBalance(balance));
        }
        JSONObject claim = cp.optJSONObject("availableClaim");
        android.util.Log.i("LurkPoints", "balance " + balance + (claim != null ? ", claim available" : ""));
        if (claim == null || channelId == null || !Prefs.autoClaim()) return;
        Twitch.persisted("ClaimCommunityPoints", HASH_CLAIM, new JSONObject().put("input",
                new JSONObject().put("channelID", channelId).put("claimID", claim.optString("id"))), true);
        // Read the balance back to show what the claim was worth.
        JSONObject d2 = Twitch.persisted("ChannelPointsContext", HASH_CONTEXT,
                new JSONObject().put("channelLogin", login), true);
        int after = d2.optJSONObject("community").optJSONObject("channel").optJSONObject("self")
                .optJSONObject("communityPoints").optInt("balance", balance);
        int gained = Math.max(0, after - balance);
        android.util.Log.i("LurkPoints", "claimed +" + gained + " -> " + after);
        lastBalance = after;
        App.ui(() -> listener.onClaimed(gained, after));
    }

    private void minuteWatched() throws IOException, JSONException {
        if (!Prefs.loggedIn()) return;
        if (broadcastId == null || channelId == null) {
            Twitch.Channel c = Twitch.channel(login);
            if (c == null || c.stream == null) return;
            channelId = c.id;
            broadcastId = c.stream.streamId;
        }
        if (spadeUrl == null) spadeUrl = findSpadeUrl();
        if (spadeUrl == null) { android.util.Log.w("LurkPoints", "no spade url found"); return; }
        JSONObject props = new JSONObject()
                .put("channel_id", channelId)
                .put("broadcast_id", broadcastId)
                .put("player", "site")
                .put("user_id", Integer.parseInt(Prefs.userId()))
                .put("live", true)
                .put("channel", login);
        JSONArray events = new JSONArray().put(new JSONObject().put("event", "minute-watched").put("properties", props));
        String b64 = Base64.encodeToString(events.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        Request req = new Request.Builder().url(spadeUrl)
                .post(new FormBody.Builder().add("data", b64).build())
                .header("User-Agent", DESKTOP_UA).build();
        try (Response r = App.http().newCall(req).execute()) {
            android.util.Log.i("LurkPoints", "minute-watched -> HTTP " + r.code());
            if (r.code() >= 400) spadeUrl = null; // look it up again next minute
        }
    }

    /** The analytics endpoint is named in the settings script the channel page loads. */
    private String findSpadeUrl() throws IOException {
        String page = get("https://www.twitch.tv/" + login);
        Matcher m = Pattern.compile("(https://static\\.twitchcdn\\.net/config/settings\\.[0-9a-f]+\\.js"
                + "|https://assets\\.twitch\\.tv/config/settings\\.[0-9a-f]+\\.js)").matcher(page);
        String src = page;
        if (m.find()) src = get(m.group(1));
        Matcher s = Pattern.compile("\"spade_url\"\\s*:\\s*\"(https://[^\"]+)\"").matcher(src);
        return s.find() ? s.group(1) : null;
    }

    private static String get(String url) throws IOException {
        Request req = new Request.Builder().url(url).header("User-Agent", DESKTOP_UA).build();
        try (Response r = App.http().newCall(req).execute()) {
            if (!r.isSuccessful() || r.body() == null) throw new IOException("HTTP " + r.code());
            return r.body().string();
        }
    }
}
