package tv.lurk;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Twitch's GraphQL API (gql.twitch.tv), the same one the website and TV apps use.
 * Anonymous calls use the web client id; signed-in calls use the Android TV client id, which the
 * device-code login token belongs to.
 */
public final class Twitch {
    public static final String WEB_CLIENT = "kimne78kx3ncx6brgo4mv6wki5h1ko";
    public static final String TV_CLIENT = "ue6666qo983tsx6so1t0vnawi233wa";
    public static final String TV_UA = "Mozilla/5.0 (Linux; Android 9; SHIELD Android TV) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    static final String ANON_DEVICE_ID = java.util.UUID.randomUUID().toString().replace("-", "");

    private Twitch() {}

    // ---- Models ----

    public static final class Stream {
        public String streamId, userId, login, displayName, title, game, thumb, avatar;
        public int viewers;
        public boolean live;
    }

    public static final class Game {
        public String id, name, displayName, boxArt;
        public int viewers;
    }

    public static final class Video {
        public String id, title, thumb, createdAt, game;
        public int lengthSeconds, views;
    }

    public static final class Channel {
        public String id, login, displayName, avatar, description;
        public Stream stream;
    }

    // ---- Transport ----

    /** Runs a raw query. Signed in when {@code auth} is set and a login exists. */
    public static JSONObject gql(String query, JSONObject vars, boolean auth) throws IOException {
        try {
            JSONObject body = new JSONObject().put("query", query);
            if (vars != null) body.put("variables", vars);
            return unwrap(post(body.toString(), auth));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** Runs a persisted query by its hash, as the official clients do. */
    public static JSONObject persisted(String op, String hash, JSONObject vars, boolean auth) throws IOException {
        try {
            JSONObject body = new JSONObject()
                    .put("operationName", op)
                    .put("variables", vars == null ? new JSONObject() : vars)
                    .put("extensions", new JSONObject().put("persistedQuery",
                            new JSONObject().put("version", 1).put("sha256Hash", hash)));
            return unwrap(post(body.toString(), auth));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    private static String post(String body, boolean auth) throws IOException {
        boolean signed = auth && Prefs.loggedIn();
        Request.Builder rb = new Request.Builder()
                .url("https://gql.twitch.tv/gql")
                .post(RequestBody.create(body, JSON))
                .header("Client-Id", signed ? TV_CLIENT : WEB_CLIENT)
                // Signed-out requests (backup streams included) use a fresh id per app run, as the
                // VAFT approach does, so they are not tied to the signed-in device.
                .header("X-Device-Id", signed ? Prefs.deviceId() : ANON_DEVICE_ID)
                .header("User-Agent", TV_UA);
        if (signed) rb.header("Authorization", "OAuth " + Prefs.token());
        try (Response r = App.http().newCall(rb.build()).execute()) {
            String s = r.body() == null ? "" : r.body().string();
            android.util.Log.i("Lurk", "gql " + r.code() + " " + s.substring(0, Math.min(300, s.length())));
            if (r.code() == 401 && signed) throw new IOException("Your Twitch login expired. Sign in again in Settings.");
            if (!r.isSuccessful()) throw new IOException("Twitch returned " + r.code());
            return s;
        }
    }

    private static JSONObject unwrap(String s) throws IOException, JSONException {
        JSONObject o = new JSONObject(s);
        JSONObject data = o.optJSONObject("data");
        JSONArray errors = o.optJSONArray("errors");
        boolean allNull = data != null && errors != null && errors.length() > 0;
        if (allNull) {
            for (java.util.Iterator<String> it = data.keys(); it.hasNext(); ) {
                if (!data.isNull(it.next())) { allNull = false; break; }
            }
        }
        if (data == null || allNull) {
            JSONArray errs = o.optJSONArray("errors");
            String msg = errs != null && errs.length() > 0 ? errs.getJSONObject(0).optString("message") : o.optString("message", s);
            throw new IOException("Twitch: " + msg);
        }
        return data;
    }

    // ---- Queries ----

    static final String STREAM_FIELDS = "id title viewersCount previewImageURL(width: 640, height: 360) "
            + "game { displayName } broadcaster { id login displayName profileImageURL(width: 70) }";

    static final String FOLLOWS_HASH = "eecf815273d3d949e5cf0085cc5084cd8a1b5b7b6f7990cf43cb0beadf546907";

    /**
     * Live channels the signed-in user follows. Twitch refuses currentUser.followedLiveUsers for
     * device-login tokens, so the follow list comes from the web app's persisted ChannelFollows
     * query, and live status from an anonymous users(ids:) lookup in batches of 100.
     */
    /** Live channels the user follows (most viewers first) and the offline ones (most recent follow first). */
    public static final class Following {
        public final List<Stream> live = new ArrayList<>();
        public final List<Channel> offline = new ArrayList<>();
    }

    public static List<Stream> followedLive() throws IOException { return following().live; }

    public static Following following() throws IOException {
        if (!Prefs.loggedIn()) throw new IOException("Sign in under Settings to see who you follow.");
        List<String> ids = new ArrayList<>();
        String cursor = null;
        try {
            for (int page = 0; page < 20; page++) {
                JSONObject vars = new JSONObject().put("limit", 100).put("order", "DESC");
                if (cursor != null) vars.put("cursor", cursor);
                JSONObject d = persisted("ChannelFollows", FOLLOWS_HASH, vars, true);
                JSONObject user = d.optJSONObject("user");
                JSONObject follows = user == null ? null : user.optJSONObject("follows");
                if (follows == null) break;
                JSONArray edges = follows.optJSONArray("edges");
                for (int i = 0; edges != null && i < edges.length(); i++) {
                    JSONObject e = edges.optJSONObject(i);
                    JSONObject n = e.optJSONObject("node");
                    if (n != null) ids.add(n.optString("id"));
                    cursor = e.optString("cursor", null);
                }
                JSONObject pi = follows.optJSONObject("pageInfo");
                if (pi == null || !pi.optBoolean("hasNextPage") || cursor == null) break;
            }
        } catch (JSONException e) {
            throw new IOException(e);
        }
        Following out = new Following();
        Map<String, JSONObject> byId = new HashMap<>();
        for (int i = 0; i < ids.size(); i += 100) {
            JSONArray chunk = new JSONArray();
            for (String id : ids.subList(i, Math.min(ids.size(), i + 100))) chunk.put(id);
            JSONObject d;
            try {
                d = gql("query($ids: [ID!]) { users(ids: $ids) { id login displayName profileImageURL(width: 150) "
                        + "stream { id title viewersCount previewImageURL(width: 640, height: 360) "
                        + "game { displayName } } } }", new JSONObject().put("ids", chunk), false);
            } catch (JSONException e) {
                throw new IOException(e);
            }
            JSONArray users = d.optJSONArray("users");
            for (int j = 0; users != null && j < users.length(); j++) {
                JSONObject u = users.optJSONObject(j);
                if (u != null) byId.put(u.optString("id"), u);
            }
        }
        for (String id : ids) {
            JSONObject u = byId.get(id);
            if (u == null) continue;
            if (u.optJSONObject("stream") != null) {
                out.live.add(fromUser(u));
            } else {
                Channel c = new Channel();
                c.id = id;
                c.login = u.optString("login");
                c.displayName = u.optString("displayName", c.login);
                c.avatar = u.optString("profileImageURL");
                out.offline.add(c);
            }
        }
        out.live.sort((a, b) -> b.viewers - a.viewers);
        return out;
    }

    public static List<Stream> topStreams() throws IOException {
        JSONObject d = gql("query { streams(first: 30) { edges { node { " + STREAM_FIELDS + " } } } }", null, false);
        return streamEdges(d.optJSONObject("streams"));
    }

    public static List<Game> topGames() throws IOException {
        JSONObject d = gql("query { games(first: 30) { edges { node { id name displayName "
                + "boxArtURL(width: 188, height: 250) viewersCount } } } }", null, false);
        List<Game> out = new ArrayList<>();
        JSONArray edges = d.optJSONObject("games").optJSONArray("edges");
        for (int i = 0; edges != null && i < edges.length(); i++) {
            JSONObject n = edges.optJSONObject(i).optJSONObject("node");
            Game g = new Game();
            g.id = n.optString("id");
            g.name = n.optString("name");
            g.displayName = n.optString("displayName", g.name);
            g.boxArt = n.optString("boxArtURL");
            g.viewers = n.optInt("viewersCount");
            out.add(g);
        }
        return out;
    }

    public static List<Stream> gameStreams(String gameName) throws IOException {
        try {
            JSONObject d = gql("query($n: String!) { game(name: $n) { streams(first: 30) { edges { node { "
                    + STREAM_FIELDS + " } } } } }", new JSONObject().put("n", gameName), false);
            JSONObject g = d.optJSONObject("game");
            return g == null ? new ArrayList<>() : streamEdges(g.optJSONObject("streams"));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** Channel search: Twitch's own search first, an exact login lookup if that fails. */
    public static List<Channel> search(String q) throws IOException {
        List<Channel> out = new ArrayList<>();
        try {
            JSONObject d = gql("query($q: String!) { searchFor(userQuery: $q, platform: \"web\") { channels { items { "
                    + "id login displayName profileImageURL(width: 70) stream { id title viewersCount "
                    + "previewImageURL(width: 640, height: 360) game { displayName } } } } } }",
                    new JSONObject().put("q", q), false);
            JSONObject sf = d.optJSONObject("searchFor");
            JSONArray items = sf == null || sf.optJSONObject("channels") == null ? null
                    : sf.optJSONObject("channels").optJSONArray("items");
            for (int i = 0; items != null && i < items.length(); i++) out.add(channelFrom(items.optJSONObject(i)));
        } catch (IOException | JSONException ignored) {
            // Fall through to the exact lookup.
        }
        if (out.isEmpty()) {
            Channel c = channel(q.trim().toLowerCase().replace(" ", ""));
            if (c != null) out.add(c);
        }
        return out;
    }

    public static Channel channel(String login) throws IOException {
        try {
            JSONObject d = gql("query($l: String!) { user(login: $l) { id login displayName description "
                    + "profileImageURL(width: 150) stream { id title viewersCount previewImageURL(width: 640, height: 360) "
                    + "game { displayName } } } }", new JSONObject().put("l", login), false);
            JSONObject u = d.optJSONObject("user");
            return u == null ? null : channelFrom(u);
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    public static List<Video> videos(String login) throws IOException {
        try {
            JSONObject d = gql("query($l: String!) { user(login: $l) { videos(first: 30, type: ARCHIVE, sort: TIME) { "
                    + "edges { node { id title lengthSeconds viewCount createdAt "
                    + "previewThumbnailURL(width: 640, height: 360) game { displayName } } } } } }",
                    new JSONObject().put("l", login), false);
            List<Video> out = new ArrayList<>();
            JSONObject u = d.optJSONObject("user");
            if (u == null || u.optJSONObject("videos") == null) return out;
            JSONArray edges = u.optJSONObject("videos").optJSONArray("edges");
            for (int i = 0; edges != null && i < edges.length(); i++) {
                JSONObject n = edges.optJSONObject(i).optJSONObject("node");
                Video v = new Video();
                v.id = n.optString("id");
                v.title = n.optString("title");
                v.lengthSeconds = n.optInt("lengthSeconds");
                v.views = n.optInt("viewCount");
                v.createdAt = n.optString("createdAt");
                v.thumb = n.optString("previewThumbnailURL");
                JSONObject g = n.optJSONObject("game");
                v.game = g == null ? "" : g.optString("displayName");
                out.add(v);
            }
            return out;
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    // ---- Parsing helpers ----

    private static List<Stream> streamEdges(JSONObject conn) {
        List<Stream> out = new ArrayList<>();
        JSONArray edges = conn == null ? null : conn.optJSONArray("edges");
        for (int i = 0; edges != null && i < edges.length(); i++) {
            JSONObject n = edges.optJSONObject(i).optJSONObject("node");
            JSONObject b = n == null ? null : n.optJSONObject("broadcaster");
            if (b == null) continue;
            Stream s = new Stream();
            s.streamId = n.optString("id");
            s.title = n.optString("title");
            s.viewers = n.optInt("viewersCount");
            s.thumb = n.optString("previewImageURL");
            JSONObject g = n.optJSONObject("game");
            s.game = g == null ? "" : g.optString("displayName");
            s.userId = b.optString("id");
            s.login = b.optString("login");
            s.displayName = b.optString("displayName", s.login);
            s.avatar = b.optString("profileImageURL");
            s.live = true;
            out.add(s);
        }
        return out;
    }

    private static Stream fromUser(JSONObject u) {
        Stream s = new Stream();
        s.userId = u.optString("id");
        s.login = u.optString("login");
        s.displayName = u.optString("displayName", s.login);
        s.avatar = u.optString("profileImageURL");
        JSONObject st = u.optJSONObject("stream");
        if (st != null) {
            s.live = true;
            s.streamId = st.optString("id");
            s.title = st.optString("title");
            s.viewers = st.optInt("viewersCount");
            s.thumb = st.optString("previewImageURL");
            JSONObject g = st.optJSONObject("game");
            s.game = g == null ? "" : g.optString("displayName");
        }
        return s;
    }

    private static Channel channelFrom(JSONObject u) {
        Channel c = new Channel();
        c.id = u.optString("id");
        c.login = u.optString("login");
        c.displayName = u.optString("displayName", c.login);
        c.avatar = u.optString("profileImageURL");
        c.description = u.optString("description");
        if (u.optJSONObject("stream") != null) c.stream = fromUser(u);
        return c;
    }
}
