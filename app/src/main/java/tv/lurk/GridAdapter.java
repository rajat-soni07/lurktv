package tv.lurk;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

/** One grid for every kind of card: live streams, games, channels and past broadcasts. */
final class GridAdapter extends RecyclerView.Adapter<GridAdapter.VH> {
    interface OnItem { void on(Object item); }

    private final List<Object> items = new ArrayList<>();
    private final OnItem click, longClick;

    GridAdapter(OnItem click, OnItem longClick) {
        this.click = click;
        this.longClick = longClick;
    }

    void set(List<?> list) {
        items.clear();
        items.addAll(list);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_card, parent, false);
        VH h = new VH(v);
        v.setOnClickListener(x -> {
            int p = h.getBindingAdapterPosition();
            if (p != RecyclerView.NO_POSITION) click.on(items.get(p));
        });
        v.setOnLongClickListener(x -> {
            int p = h.getBindingAdapterPosition();
            if (p == RecyclerView.NO_POSITION || longClick == null) return false;
            longClick.on(items.get(p));
            return true;
        });
        v.setOnFocusChangeListener((x, f) -> {
            h.frame.setForeground(f ? x.getContext().getDrawable(R.drawable.focus_ring) : null);
            x.animate().scaleX(f ? 1.05f : 1f).scaleY(f ? 1.05f : 1f)
                .translationZ(f ? 8f : 0f).setDuration(120).start();
        });
        return h;
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        Object o = items.get(position);
        h.resume.setVisibility(View.GONE);
        h.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        int thumbPx = Util.dp(h.itemView.getContext(), 220);
        if (o instanceof Twitch.Stream) {
            Twitch.Stream s = (Twitch.Stream) o;
            h.frame.setRatio(9f / 16f);
            Images.thumb(h.thumb, s.thumb, thumbPx);
            badge(h, "● " + Util.count(s.viewers), true);
            h.line1.setText(Emojis.of(s.title));
            h.line2.setText(Emojis.of(s.displayName + (s.game == null || s.game.isEmpty() ? "" : " · " + s.game)));
        } else if (o instanceof Twitch.Game) {
            Twitch.Game g = (Twitch.Game) o;
            h.frame.setRatio(4f / 3f);
            Images.thumb(h.thumb, g.boxArt, thumbPx);
            h.badge.setVisibility(View.GONE);
            h.line1.setText(Emojis.of(g.displayName));
            h.line2.setText(Emojis.of(Util.count(g.viewers) + " watching"));
        } else if (o instanceof Twitch.Video) {
            Twitch.Video v = (Twitch.Video) o;
            h.frame.setRatio(9f / 16f);
            Images.thumb(h.thumb, v.thumb, thumbPx);
            badge(h, Util.clock(v.lengthSeconds * 1000L), false);
            h.line1.setText(Emojis.of(v.title));
            h.line2.setText(Emojis.of(Util.ago(v.createdAt) + (v.game.isEmpty() ? "" : " · " + v.game)));
            long pos = Prefs.vodPosition(v.id);
            if (pos > 0 && v.lengthSeconds > 0) {
                h.resume.setVisibility(View.VISIBLE);
                ViewGroup.LayoutParams lp = h.resume.getLayoutParams();
                h.frame.post(() -> {
                    lp.width = (int) (h.frame.getWidth() * Math.min(1f, pos / (v.lengthSeconds * 1000f)));
                    h.resume.setLayoutParams(lp);
                });
            }
        } else if (o instanceof Twitch.Channel) {
            Twitch.Channel c = (Twitch.Channel) o;
            h.frame.setRatio(9f / 16f);
            if (c.stream != null) {
                Images.thumb(h.thumb, c.stream.thumb, thumbPx);
                badge(h, "● " + Util.count(c.stream.viewers), true);
                h.line2.setText(Emojis.of(c.stream.title));
            } else {
                h.thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
                Images.thumb(h.thumb, c.avatar, thumbPx);
                badge(h, "Offline", false);
                h.line2.setText(Emojis.of("Past broadcasts"));
            }
            h.line1.setText(Emojis.of(c.displayName));
        }
    }

    private static void badge(VH h, String text, boolean live) {
        h.badge.setVisibility(View.VISIBLE);
        h.badge.setText(text);
        h.badge.setBackgroundResource(live ? R.drawable.badge_live : R.drawable.badge_dark);
    }

    @Override
    public int getItemCount() { return items.size(); }

    static final class VH extends RecyclerView.ViewHolder {
        final AspectFrame frame;
        final ImageView thumb;
        final TextView badge, line1, line2;
        final View resume;

        VH(View v) {
            super(v);
            frame = v.findViewById(R.id.frame);
            thumb = v.findViewById(R.id.thumb);
            badge = v.findViewById(R.id.badge);
            line1 = v.findViewById(R.id.line1);
            line2 = v.findViewById(R.id.line2);
            resume = v.findViewById(R.id.resume);
        }
    }
}
