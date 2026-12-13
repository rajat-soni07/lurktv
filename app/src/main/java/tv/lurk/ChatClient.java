package tv.lurk;

import androidx.annotation.NonNull;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/** Read-only Twitch chat over IRC-on-WebSocket, as an anonymous viewer. Reconnects on drop. */
public final class ChatClient extends WebSocketListener {
    public interface Listener {
        void onChat(Msg m);
        void onClear(String userIdOrNull, String msgIdOrNull);
        void onStatus(String text);
    }

    /** One parsed chat line. */
    public static final class Msg {
        public String id, userId, name, color, text, emotesTag, system;
        public boolean action;
    }

    private final String channel;
    private final Listener listener;
    private WebSocket ws;
    private boolean closed;
    private int backoff = 1;

    public ChatClient(String channelLogin, Listener l) {
        this.channel = channelLogin.toLowerCase();
        this.listener = l;
    }

    public void connect() {
        closed = false;
        Request req = new Request.Builder().url("wss://irc-ws.chat.twitch.tv:443").build();
        ws = App.http().newWebSocket(req, this);
    }

    public void close() {
        closed = true;
        if (ws != null) ws.close(1000, null);
    }

    @Override
    public void onOpen(@NonNull WebSocket w, @NonNull Response r) {
        backoff = 1;
        w.send("CAP REQ :twitch.tv/tags twitch.tv/commands");
        w.send("PASS SCHMOOPIIE");
        w.send("NICK justinfan" + (10000 + new Random().nextInt(80000)));
        w.send("JOIN #" + channel);
        App.ui(() -> listener.onStatus("Connected to chat"));
    }

    @Override
    public void onMessage(@NonNull WebSocket w, @NonNull String text) {
        for (String line : text.split("\r\n")) {
            if (line.isEmpty()) continue;
            if (line.startsWith("PING")) { w.send("PONG :tmi.twitch.tv"); continue; }
            handle(line);
        }
    }

    @Override
    public void onFailure(@NonNull WebSocket w, @NonNull Throwable t, Response r) { retry(); }

    @Override
    public void onClosed(@NonNull WebSocket w, int code, @NonNull String reason) { retry(); }

    private void retry() {
        if (closed) return;
        int delay = backoff;
        backoff = Math.min(backoff * 2, 30);
        App.ui(() -> listener.onStatus("Chat disconnected, retrying in " + delay + "s"));
        App.uiDelayed(() -> { if (!closed) connect(); }, delay * 1000L);
    }

    private void handle(String line) {
        Map<String, String> tags = new HashMap<>();
        String rest = line;
        if (rest.startsWith("@")) {
            int sp = rest.indexOf(' ');
            if (sp < 0) return;
            for (String kv : rest.substring(1, sp).split(";")) {
                int eq = kv.indexOf('=');
                if (eq > 0) tags.put(kv.substring(0, eq), unescape(kv.substring(eq + 1)));
            }
            rest = rest.substring(sp + 1);
        }
        String prefix = "";
        if (rest.startsWith(":")) {
            int sp = rest.indexOf(' ');
            if (sp < 0) return;
            prefix = rest.substring(1, sp);
            rest = rest.substring(sp + 1);
        }
        int sp = rest.indexOf(' ');
        String cmd = sp < 0 ? rest : rest.substring(0, sp);
        String params = sp < 0 ? "" : rest.substring(sp + 1);
        int colon = params.indexOf(" :");
        String trailing = colon >= 0 ? params.substring(colon + 2) : "";

        switch (cmd) {
            case "PRIVMSG": {
                Msg m = base(tags, prefix);
                String t = trailing;
                if (t.startsWith("\u0001ACTION ") && t.endsWith("\u0001")) {
                    m.action = true;
                    t = t.substring(8, t.length() - 1);
                }
                m.text = t;
                App.ui(() -> listener.onChat(m));
                break;
            }
            case "USERNOTICE": {
                Msg m = base(tags, prefix);
                m.system = tags.get("system-msg");
                m.text = trailing;
                App.ui(() -> listener.onChat(m));
                break;
            }
            case "CLEARCHAT": {
                String uid = tags.get("target-user-id");
                App.ui(() -> listener.onClear(uid, null));
                break;
            }
            case "CLEARMSG": {
                String mid = tags.get("target-msg-id");
                App.ui(() -> listener.onClear(null, mid));
                break;
            }
            case "RECONNECT":
                if (ws != null) ws.cancel();
                break;
            default:
                break;
        }
    }

    private static Msg base(Map<String, String> tags, String prefix) {
        Msg m = new Msg();
        m.id = tags.get("id");
        m.userId = tags.get("user-id");
        String login = prefix.contains("!") ? prefix.substring(0, prefix.indexOf('!')) : prefix;
        String dn = tags.get("display-name");
        m.name = dn == null || dn.isEmpty() ? login : dn;
        m.color = tags.get("color");
        m.emotesTag = tags.get("emotes");
        return m;
    }

    private static String unescape(String v) {
        if (v.indexOf('\\') < 0) return v;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '\\' && i + 1 < v.length()) {
                char n = v.charAt(++i);
                switch (n) {
                    case 's': sb.append(' '); break;
                    case ':': sb.append(';'); break;
                    case 'r': sb.append('\r'); break;
                    case 'n': sb.append('\n'); break;
                    default: sb.append(n);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
