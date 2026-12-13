package tv.lurk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** A channel: the live stream first if it's on, then past broadcasts. */
public final class ChannelActivity extends Activity {
    static Intent intent(Context c, String login, String name) {
        return new Intent(c, ChannelActivity.class).putExtra("login", login).putExtra("name", name);
    }

    private String login;
    private Twitch.Channel channel;
    private GridAdapter adapter;
    private RecyclerView grid;
    private boolean loaded;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_channel);
        login = getIntent().getStringExtra("login");
        ((TextView) findViewById(R.id.name)).setText(getIntent().getStringExtra("name"));
        grid = findViewById(R.id.grid);
        grid.setLayoutManager(new GridLayoutManager(this, 3));
        grid.setItemAnimator(null);
        adapter = new GridAdapter(this::open, null);
        grid.setAdapter(adapter);
    }

    @Override
    protected void onResume() {
        super.onResume();
        load(); // again on return, so resume bars are current
    }

    private void load() {
        App.bg(() -> {
            Twitch.Channel c = null;
            List<Twitch.Video> vids = new ArrayList<>();
            String err = null;
            try {
                c = Twitch.channel(login);
                vids = Twitch.videos(login);
            } catch (IOException e) {
                err = e.getMessage();
            }
            Twitch.Channel fc = c;
            List<Twitch.Video> fv = vids;
            String ferr = err;
            App.ui(() -> {
                if (isDestroyed()) return;
                findViewById(R.id.progress).setVisibility(View.GONE);
                channel = fc;
                List<Object> items = new ArrayList<>();
                TextView status = findViewById(R.id.status);
                if (fc != null) {
                    ((TextView) findViewById(R.id.name)).setText(fc.displayName);
                    ImageView av = findViewById(R.id.avatar);
                    Util.round(av);
                    Images.thumb(av, fc.avatar, Util.dp(this, 56));
                    if (fc.stream != null) {
                        items.add(fc.stream);
                        status.setText("Live now · " + Util.count(fc.stream.viewers) + " watching");
                    } else {
                        status.setText("Offline · " + fv.size() + " past broadcasts");
                    }
                }
                items.addAll(fv);
                int focused = grid.getFocusedChild() == null ? 0 : grid.getChildAdapterPosition(grid.getFocusedChild());
                adapter.set(items);
                TextView empty = findViewById(R.id.empty);
                if (ferr != null || items.isEmpty()) {
                    empty.setText(ferr != null ? ferr : "No past broadcasts.");
                    empty.setVisibility(View.VISIBLE);
                }
                int target = loaded ? Math.max(0, focused) : 0;
                loaded = true;
                grid.post(() -> {
                    RecyclerView.ViewHolder h = grid.findViewHolderForAdapterPosition(target);
                    if (h != null) h.itemView.requestFocus();
                });
            });
        });
    }

    private void open(Object o) {
        if (o instanceof Twitch.Stream) {
            Twitch.Stream s = (Twitch.Stream) o;
            startActivity(PlayerActivity.live(this, s.login, s.displayName, channel == null ? s.userId : channel.id,
                    s.title, s.game, s.viewers));
        } else if (o instanceof Twitch.Video) {
            Twitch.Video v = (Twitch.Video) o;
            startActivity(PlayerActivity.vod(this, login, channel == null ? login : channel.displayName, v.id, v.title,
                    v.lengthSeconds));
        }
    }
}
