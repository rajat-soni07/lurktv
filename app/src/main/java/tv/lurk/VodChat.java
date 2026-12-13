package tv.lurk;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayDeque;

/**
 * Replays a past broadcast's chat in step with the video. Comments are fetched from Twitch a page
 * at a time (about 30 s of chat) and handed to the chat list when the video reaches their time.
 * A seek clears the list and starts again from the new position.
 */
final class VodChat {
    interface Clock { long positionMs(); }
    interface Listener {
        void onChat(ChatClient.Msg m);
        void onReset();
    }

    private static final String FIELDS = "edges { cursor node { id contentOffsetSeconds "
            + "commenter { id displayName login } message { userColor fragments { text emote { emoteID } } } } } "
            + "pageInfo { hasNextPage }";

    private static final class Comment {
        int offset;
        ChatClient.Msg msg;
    }

    private final String videoId;
    private final Clock clock;
    private final Listener listener;
    private final ArrayDeque<Comment> queue = new ArrayDeque<>();
    private String cursor;
    private boolean hasMore = true, fetching, running;
    /** Comments up to this offset (seconds) are already queued or shown. */
    private int loadedTo = -1;
    private int lastPos = -1;
    /** Bumped on every reset so a page fetched for an old position is dropped. */
    private int generation;

    private final Runnable tick = this::tick;

    VodChat(String videoId, Clock clock, Listener listener) {
        this.videoId = videoId;
        this.clock = clock;
        this.listener = listener;
    }

    void start() {
        running = true;
        App.ui(tick);
    }

    void stop() {
        running = false;
        App.cancelUi(tick);
    }

    private void tick() {
        if (!running) return;
        int pos = (int) (clock.positionMs() / 1000);
        // A jump back, or forward past what is loaded, means a seek: start over from there.
        if (lastPos >= 0 && (pos < lastPos - 2 || (pos > lastPos + 10 && pos > loadedTo))) reset(pos);
        lastPos = pos;
        while (!queue.isEmpty() && queue.peekFirst().offset <= pos) {
            listener.onChat(queue.pollFirst().msg);
        }
        if (!fetching && hasMore && loadedTo < pos + 20) fetch(pos);
        App.uiDelayed(tick, 500);
    }

    private void reset(int pos) {
        generation++;
        queue.clear();
        cursor = null;
        hasMore = true;
        fetching = false;
        loadedTo = -1;
        listener.onReset();
        lastPos = pos;
    }

    private void fetch(int pos) {
        fetching = true;
        int gen = generation;
        String after = cursor;
        App.bg(() -> {
            JSONObject comments = null;
            try {
                JSONObject vars = new JSONObject().put("id", videoId);
                String q;
                if (after != null) {
                    vars.put("after", after);
                    q = "query($id: ID!, $after: Cursor) { video(id: $id) { comments(after: $after) { " + FIELDS + " } } }";
                } else {
                    vars.put("o", Math.max(0, pos - 5));
                    q = "query($id: ID!, $o: Int) { video(id: $id) { comments(contentOffsetSeconds: $o) { " + FIELDS + " } } }";
                }
                JSONObject v = Twitch.gql(q, vars, false).optJSONObject("video");
                comments = v == null ? null : v.optJSONObject("comments");
            } catch (IOException | JSONException ignored) {
            }
            JSONObject c = comments;
            App.ui(() -> {
                if (gen != generation) return;
                fetching = false;
                if (c == null) { hasMore = false; return; }
                add(c);
            });
        });
    }

    private void add(JSONObject comments) {
        JSONArray edges = comments.optJSONArray("edges");
        JSONObject pi = comments.optJSONObject("pageInfo");
        hasMore = pi != null && pi.optBoolean("hasNextPage");
        int pos = lastPos;
        for (int i = 0; edges != null && i < edges.length(); i++) {
            JSONObject e = edges.optJSONObject(i);
            cursor = e.optString("cursor", cursor);
            JSONObject n = e.optJSONObject("node");
            if (n == null) continue;
            Comment c = new Comment();
            c.offset = n.optInt("contentOffsetSeconds");
            if (c.offset <= loadedTo) continue;
            c.msg = toMsg(n);
            // The first page after a seek starts a few seconds back: show those at once.
            if (c.offset < pos) listener.onChat(c.msg);
            else queue.addLast(c);
        }
        if (edges != null && edges.length() > 0) {
            JSONObject last = edges.optJSONObject(edges.length() - 1).optJSONObject("node");
            if (last != null) loadedTo = Math.max(loadedTo, last.optInt("contentOffsetSeconds"));
        }
        if (!hasMore) loadedTo = Integer.MAX_VALUE;
    }

    /** Builds a chat message in the IRC shape, emote ranges by code point, so ChatAdapter renders it as live chat. */
    private static ChatClient.Msg toMsg(JSONObject n) {
        ChatClient.Msg m = new ChatClient.Msg();
        m.id = n.optString("id");
        JSONObject who = n.optJSONObject("commenter");
        m.userId = who == null ? null : who.optString("id");
        m.name = who == null ? "?" : who.optString("displayName", who.optString("login"));
        JSONObject msg = n.optJSONObject("message");
        m.color = msg == null ? null : msg.optString("userColor", null);
        if ("null".equals(m.color)) m.color = null;
        StringBuilder text = new StringBuilder();
        StringBuilder tag = new StringBuilder();
        JSONArray frags = msg == null ? null : msg.optJSONArray("fragments");
        int cp = 0;
        for (int i = 0; frags != null && i < frags.length(); i++) {
            JSONObject f = frags.optJSONObject(i);
            String t = f.optString("text");
            JSONObject emote = f.optJSONObject("emote");
            int len = t.codePointCount(0, t.length());
            if (emote != null && len > 0) {
                if (tag.length() > 0) tag.append('/');
                tag.append(emote.optString("emoteID")).append(':').append(cp).append('-').append(cp + len - 1);
            }
            text.append(t);
            cp += len;
        }
        m.text = text.toString();
        m.emotesTag = tag.length() > 0 ? tag.toString() : null;
        return m;
    }
}
