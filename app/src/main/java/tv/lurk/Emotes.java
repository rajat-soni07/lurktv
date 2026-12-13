package tv.lurk;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import okhttp3.Request;
import okhttp3.Response;

/**
 * Third-party emotes: 7TV, BetterTTV and FrankerFaceZ, global and per channel.
 * Lookup order: channel 7TV, BTTV, FFZ, then global 7TV, BTTV, FFZ.
 */
public final class Emotes {
    public static final class Emote {
        public final String name, url;
        public final boolean zeroWidth;

        Emote(String name, String url, boolean zeroWidth) {
            this.name = name;
            this.url = url;
            this.zeroWidth = zeroWidth;
        }
    }

    private static volatile Map<String, Emote> global;
    private volatile Map<String, Emote> channel = new HashMap<>();

    public Emote find(String word) {
        Emote e = channel.get(word);
        if (e != null) return e;
        Map<String, Emote> g = global;
        return g == null ? null : g.get(word);
    }

    /** Loads globals once per process and this channel's sets. Blocking: call off the UI thread. */
    public void load(String channelId) {
        if (global == null) {
            Map<String, Emote> g = new HashMap<>();
            if (Prefs.emotes7tv()) seventv(g, "https://7tv.io/v3/emote-sets/global", false);
            if (Prefs.emotesBttv()) bttv(g, "https://api.betterttv.net/3/cached/emotes/global");
            if (Prefs.emotesFfz()) ffz(g, "https://api.betterttv.net/3/cached/frankerfacez/emotes/global");
            global = g;
        }
        if (channelId == null || channelId.isEmpty()) return;
        Map<String, Emote> c = new HashMap<>();
        if (Prefs.emotes7tv()) seventv(c, "https://7tv.io/v3/users/twitch/" + channelId, true);
        if (Prefs.emotesBttv()) bttv(c, "https://api.betterttv.net/3/cached/users/twitch/" + channelId);
        if (Prefs.emotesFfz()) ffz(c, "https://api.betterttv.net/3/cached/frankerfacez/users/twitch/" + channelId);
        channel = c;
    }

    private static void seventv(Map<String, Emote> into, String url, boolean user) {
        try {
            JSONObject o = new JSONObject(get(url));
            JSONObject set = user ? o.optJSONObject("emote_set") : o;
            JSONArray arr = set == null ? null : set.optJSONArray("emotes");
            for (int i = 0; arr != null && i < arr.length(); i++) {
                JSONObject e = arr.getJSONObject(i);
                JSONObject data = e.optJSONObject("data");
                JSONObject host = data == null ? null : data.optJSONObject("host");
                if (host == null) continue;
                String base = host.optString("url");
                if (base.startsWith("//")) base = "https:" + base;
                boolean zw = (e.optInt("flags") & 1) != 0;
                into.putIfAbsent(e.optString("name"), new Emote(e.optString("name"), base + "/2x.webp", zw));
            }
        } catch (IOException | JSONException ignored) {
        }
    }

    private static void bttv(Map<String, Emote> into, String url) {
        try {
            String body = get(url);
            if (body.trim().startsWith("[")) {
                bttvArray(into, new JSONArray(body));
            } else {
                JSONObject o = new JSONObject(body);
                bttvArray(into, o.optJSONArray("channelEmotes"));
                bttvArray(into, o.optJSONArray("sharedEmotes"));
            }
        } catch (IOException | JSONException ignored) {
        }
    }

    private static void bttvArray(Map<String, Emote> into, JSONArray arr) {
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject e = arr.optJSONObject(i);
            if (e == null) continue;
            String code = e.optString("code");
            into.putIfAbsent(code, new Emote(code, "https://cdn.betterttv.net/emote/" + e.optString("id") + "/2x", false));
        }
    }

    private static void ffz(Map<String, Emote> into, String url) {
        try {
            JSONArray arr = new JSONArray(get(url));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject e = arr.getJSONObject(i);
                JSONObject img = e.optJSONObject("images");
                if (img == null) continue;
                String u = img.optString("2x", null);
                if (u == null || u.isEmpty() || "null".equals(u)) u = img.optString("1x");
                String code = e.optString("code");
                into.putIfAbsent(code, new Emote(code, u, false));
            }
        } catch (IOException | JSONException ignored) {
        }
    }

    private static String get(String url) throws IOException {
        try (Response r = App.http().newCall(new Request.Builder().url(url).build()).execute()) {
            if (!r.isSuccessful() || r.body() == null) throw new IOException("HTTP " + r.code());
            return r.body().string();
        }
    }
}
