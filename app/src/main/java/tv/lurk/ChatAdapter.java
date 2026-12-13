package tv.lurk;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The chat list: builds each line with Twitch, 7TV, BTTV and FFZ emotes inline. */
final class ChatAdapter extends RecyclerView.Adapter<ChatAdapter.VH> {
    private static final int MAX_LINES = 100;
    /** Only emotes in the newest lines animate; older ones hold their frame (saves render-thread CPU). */
    private static final int ANIMATED_LINES = 10;
    /** Incoming messages are added in batches, one layout pass per batch instead of per message. */
    private static final long FLUSH_MS = 300;
    private static final int[] DEFAULT_COLORS = {
            0xFFFF4A4A, 0xFF4A7BFF, 0xFF2ECC71, 0xFFB22222, 0xFFFF7F50, 0xFF9ACD32, 0xFFFF6347,
            0xFF2E8B57, 0xFFDAA520, 0xFFD2691E, 0xFF5F9EA0, 0xFF1E90FF, 0xFFFF69B4, 0xFF8A2BE2, 0xFF00FF7F};

    static final class Line {
        String id, userId;
        CharSequence text;
        java.util.Set<String> urls = new java.util.HashSet<>();
    }

    private final List<Line> pending = new ArrayList<>();
    private boolean flushQueued;
    private java.util.Set<String> buildingUrls;
    private final Map<String, android.graphics.drawable.AnimatedImageDrawable> animated = new HashMap<>();

    private final List<Line> lines = new ArrayList<>();
    private final RecyclerView rv;
    private final Emotes emotes;
    private float textSp;
    private int emoteHeight;
    private boolean refreshQueued;

    ChatAdapter(RecyclerView rv, Emotes emotes) {
        this.rv = rv;
        this.emotes = emotes;
        setHasStableIds(false);
        applySize();
    }

    void applySize() {
        textSp = new float[]{13f, 16f, 20f}[Math.max(0, Math.min(2, Prefs.chatSize()))];
        emoteHeight = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, textSp * 1.5f,
                rv.getResources().getDisplayMetrics()));
        notifyDataSetChanged();
    }

    void add(ChatClient.Msg m) {
        Line l = new Line();
        l.id = m.id;
        l.userId = m.userId;
        buildingUrls = l.urls;
        l.text = Emojis.of(build(m));
        buildingUrls = null;
        if (l.text.length() == 0) return;
        pending.add(l);
        if (!flushQueued) {
            flushQueued = true;
            rv.postDelayed(this::flush, FLUSH_MS);
        }
    }

    private void flush() {
        flushQueued = false;
        if (pending.isEmpty()) return;
        LinearLayoutManager lm = (LinearLayoutManager) rv.getLayoutManager();
        boolean atBottom = lm == null || lm.findLastVisibleItemPosition() >= lines.size() - 2;
        // A burst bigger than the list only needs its newest lines.
        List<Line> batch = pending.size() > MAX_LINES ? pending.subList(pending.size() - MAX_LINES, pending.size()) : pending;
        int start = lines.size();
        lines.addAll(batch);
        pending.clear();
        notifyItemRangeInserted(start, lines.size() - start);
        if (lines.size() > MAX_LINES) {
            int drop = lines.size() - MAX_LINES;
            lines.subList(0, drop).clear();
            notifyItemRangeRemoved(0, drop);
        }
        if (atBottom) rv.scrollToPosition(lines.size() - 1);
        updateAnimations();
    }

    /** Animates emotes that appear in the newest lines and freezes the rest. */
    private void updateAnimations() {
        java.util.Set<String> live = new java.util.HashSet<>();
        for (int i = Math.max(0, lines.size() - ANIMATED_LINES); i < lines.size(); i++) live.addAll(lines.get(i).urls);
        for (Map.Entry<String, android.graphics.drawable.AnimatedImageDrawable> e : animated.entrySet()) {
            boolean on = live.contains(e.getKey());
            if (on && !e.getValue().isRunning()) e.getValue().start();
            else if (!on && e.getValue().isRunning()) e.getValue().stop();
        }
    }

    void status(String text) {
        ChatClient.Msg m = new ChatClient.Msg();
        m.system = text;
        m.text = "";
        add(m);
    }

    void clear(String userId, String msgId) {
        if (userId == null && msgId == null) {
            lines.clear();
            notifyDataSetChanged();
            return;
        }
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            if ((userId != null && userId.equals(l.userId)) || (msgId != null && msgId.equals(l.id))) {
                SpannableStringBuilder sb = new SpannableStringBuilder("<message deleted>");
                sb.setSpan(new ForegroundColorSpan(0xFF8A8A94), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                l.text = sb;
                notifyItemChanged(i);
            }
        }
    }

    private CharSequence build(ChatClient.Msg m) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (m.system != null && !m.system.isEmpty()) {
            sb.append(m.system);
            sb.setSpan(new ForegroundColorSpan(0xFFBF94FF), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new StyleSpan(Typeface.ITALIC), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (m.text == null || m.text.isEmpty()) return sb;
            sb.append('\n');
        }
        if (m.text == null || m.text.isEmpty() || m.name == null) return sb;
        int color = nameColor(m);
        int ns = sb.length();
        sb.append(m.name);
        sb.setSpan(new ForegroundColorSpan(color), ns, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new StyleSpan(Typeface.BOLD), ns, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.append(m.action ? " " : ": ");
        int bodyStart = sb.length();
        appendBody(sb, m.text, m.emotesTag);
        if (m.action) {
            sb.setSpan(new ForegroundColorSpan(color), bodyStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb;
    }

    /** Twitch emote positions count Unicode code points, so walk the text by code point. */
    private void appendBody(SpannableStringBuilder sb, String text, String emotesTag) {
        int[] cps = text.codePoints().toArray();
        Map<Integer, int[]> twitch = new HashMap<>(); // start -> {end}
        Map<Integer, String> twitchIds = new HashMap<>();
        if (emotesTag != null && !emotesTag.isEmpty()) {
            for (String part : emotesTag.split("/")) {
                int c = part.indexOf(':');
                if (c < 0) continue;
                String id = part.substring(0, c);
                for (String range : part.substring(c + 1).split(",")) {
                    int dash = range.indexOf('-');
                    if (dash < 0) continue;
                    try {
                        int s = Integer.parseInt(range.substring(0, dash));
                        int e = Integer.parseInt(range.substring(dash + 1));
                        twitch.put(s, new int[]{e});
                        twitchIds.put(s, id);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        int i = 0;
        StringBuilder word = new StringBuilder();
        while (i < cps.length) {
            int[] te = twitch.get(i);
            if (te != null && te[0] < cps.length) {
                flushWord(sb, word);
                String name = new String(cps, i, te[0] - i + 1);
                appendEmote(sb, name, "https://static-cdn.jtvnw.net/emoticons/v2/" + twitchIds.get(i) + "/default/dark/1.0");
                i = te[0] + 1;
                continue;
            }
            int cp = cps[i];
            if (cp == ' ') {
                flushWord(sb, word);
                sb.append(' ');
            } else {
                word.appendCodePoint(cp);
            }
            i++;
        }
        flushWord(sb, word);
    }

    private void flushWord(SpannableStringBuilder sb, StringBuilder word) {
        if (word.length() == 0) return;
        String w = word.toString();
        word.setLength(0);
        Emotes.Emote e = emotes.find(w);
        if (e != null) appendEmote(sb, w, e.url);
        else sb.append(w);
    }

    private void appendEmote(SpannableStringBuilder sb, String name, String url) {
        int s = sb.length();
        sb.append(name);
        if (buildingUrls != null) buildingUrls.add(url);
        EmoteSpan span = new EmoteSpan(null, emoteHeight);
        Drawable d = Images.emote(url, loaded -> {
            span.drawable = loaded;
            track(url, loaded);
            refreshUrl(url);
        });
        span.drawable = d;
        if (d != null) track(url, d);
        sb.setSpan(span, s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void track(String url, Drawable d) {
        if (d instanceof android.graphics.drawable.AnimatedImageDrawable) {
            animated.put(url, (android.graphics.drawable.AnimatedImageDrawable) d);
        }
    }

    private final java.util.Set<String> loadedSinceRefresh = new java.util.HashSet<>();

    /** An emote finished loading: re-lay out only the visible lines that contain it. */
    private void refreshUrl(String url) {
        loadedSinceRefresh.add(url);
        if (refreshQueued) return;
        refreshQueued = true;
        rv.postDelayed(() -> {
            refreshQueued = false;
            LinearLayoutManager lm = (LinearLayoutManager) rv.getLayoutManager();
            if (lm != null) {
                int first = Math.max(0, lm.findFirstVisibleItemPosition());
                int last = Math.min(lines.size() - 1, lm.findLastVisibleItemPosition());
                for (int i = first; i <= last; i++) {
                    for (String u : lines.get(i).urls) {
                        if (loadedSinceRefresh.contains(u)) { notifyItemChanged(i); break; }
                    }
                }
            }
            loadedSinceRefresh.clear();
            updateAnimations();
        }, 150);
    }


    private static int nameColor(ChatClient.Msg m) {
        int c;
        if (m.color != null && m.color.startsWith("#")) {
            try { c = Color.parseColor(m.color); } catch (IllegalArgumentException e) { c = fallback(m); }
        } else {
            c = fallback(m);
        }
        // Lift very dark names so they read on a dark background.
        float[] hsv = new float[3];
        Color.colorToHSV(c, hsv);
        if (hsv[2] < 0.55f) hsv[2] = 0.55f + hsv[2] * 0.3f;
        return Color.HSVToColor(hsv);
    }

    private static int fallback(ChatClient.Msg m) {
        String k = m.name == null ? "" : m.name;
        return DEFAULT_COLORS[Math.abs(k.hashCode()) % DEFAULT_COLORS.length];
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        TextView tv = new TextView(parent.getContext());
        tv.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int pad = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 3, parent.getResources().getDisplayMetrics()));
        tv.setPadding(pad * 3, pad, pad * 3, pad);
        tv.setTextColor(0xFFEFEFF1);
        tv.setFocusable(false);
        return new VH(tv);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        h.tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        h.tv.setText(lines.get(position).text);
    }

    @Override
    public int getItemCount() { return lines.size(); }

    static final class VH extends RecyclerView.ViewHolder {
        final TextView tv;
        VH(TextView tv) { super(tv); this.tv = tv; }
    }
}
