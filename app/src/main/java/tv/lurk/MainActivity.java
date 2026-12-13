package tv.lurk;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Home: sidebar on the left (Following, Live, Games, Search, Settings), a grid on the right. */
public final class MainActivity extends Activity {
    private static final int FOLLOWING = 0, LIVE = 1, GAMES = 2, SEARCH = 3, SETTINGS = 4, GAME = 5;

    private TextView[] navItems;
    private TextView title, empty, navUser;
    private EditText search;
    private RecyclerView grid;
    private GridLayoutManager layout;
    private ScrollView settings;
    private LinearLayout settingsList;
    private View progress;
    private GridAdapter adapter;

    private int section = -1;
    private String gameName;
    private int loadToken;
    private boolean focusAfterLoad;
    private Runnable focusSelect;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        title = findViewById(R.id.title);
        empty = findViewById(R.id.empty);
        navUser = findViewById(R.id.nav_user);
        search = findViewById(R.id.search);
        grid = findViewById(R.id.grid);
        settings = findViewById(R.id.settings);
        settingsList = findViewById(R.id.settings_list);
        progress = findViewById(R.id.progress);

        navItems = new TextView[]{findViewById(R.id.nav_following), findViewById(R.id.nav_live),
                findViewById(R.id.nav_games), findViewById(R.id.nav_search), findViewById(R.id.nav_settings)};
        for (int i = 0; i < navItems.length; i++) {
            int idx = i;
            navItems[i].setOnFocusChangeListener((v, has) -> {
                if (!has) return;
                if (focusSelect != null) App.cancelUi(focusSelect);
                focusSelect = () -> select(idx, false);
                App.uiDelayed(focusSelect, 220);
            });
            navItems[i].setOnKeyListener((v, code, e) -> {
                if (code != KeyEvent.KEYCODE_DPAD_RIGHT || e.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (focusSelect != null) App.cancelUi(focusSelect);
                select(idx, false);
                focusContent();
                return true;
            });
            navItems[i].setOnClickListener(v -> {
                select(idx, false);
                focusContent();
            });
        }

        adapter = new GridAdapter(this::open, this::openChannelPage);
        layout = new GridLayoutManager(this, 3);
        // Following mixes sizes on a 6-column grid: live cards take 2 columns (3 a row),
        // offline avatars 1 (6 a row), headings the full width.
        layout.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override public int getSpanSize(int position) {
                Object o = adapter == null ? null : adapter.item(position);
                int span = layout.getSpanCount();
                if (o instanceof GridAdapter.Header) return span;
                if (o instanceof GridAdapter.Offline) return 1;
                return span == 6 ? 2 : 1;
            }
        });
        grid.setLayoutManager(layout);
        grid.setAdapter(adapter);
        grid.setItemAnimator(null);
        // The emoji font arrives a moment after start; redraw titles once it has.
        try {
            androidx.emoji2.text.EmojiCompat.get().registerInitCallback(new androidx.emoji2.text.EmojiCompat.InitCallback() {
                @Override public void onInitialized() { adapter.notifyDataSetChanged(); }
            });
        } catch (IllegalStateException ignored) {
        }

        search.setOnEditorActionListener((v, actionId, e) -> {
            boolean go = actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE
                    || (e != null && e.getKeyCode() == KeyEvent.KEYCODE_ENTER && e.getAction() == KeyEvent.ACTION_DOWN);
            if (!go) return false;
            runSearch();
            return true;
        });

        int start = Prefs.loggedIn() ? FOLLOWING : LIVE;
        section = start;
        navItems[start].post(() -> navItems[start].requestFocus());
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateUser();
        if (section == FOLLOWING || section == LIVE) select(section, true);
    }

    private String avatarFor;

    /** Sidebar footer: avatar and name when signed in, a quiet hint when not. */
    private void updateUser() {
        android.widget.ImageView av = findViewById(R.id.nav_avatar);
        if (!Prefs.loggedIn()) {
            av.setVisibility(View.GONE);
            navUser.setText("Not signed in");
            return;
        }
        String login = Prefs.userLogin();
        navUser.setText(login);
        av.setVisibility(View.VISIBLE);
        Util.round(av);
        if (login.equals(avatarFor)) return;
        avatarFor = login;
        App.bg(() -> {
            try {
                Twitch.Channel c = Twitch.channel(login);
                if (c != null && c.avatar != null) App.ui(() -> Images.thumb(av, c.avatar, Util.dp(this, 32)));
            } catch (IOException ignored) {
            }
        });
    }

    private void select(int s, boolean force) {
        if (s == section && !force) return;
        section = s;
        for (int i = 0; i < navItems.length; i++) navItems[i].setActivated(i == s || (s == GAME && i == GAMES));
        search.setVisibility(s == SEARCH ? View.VISIBLE : View.GONE);
        settings.setVisibility(s == SETTINGS ? View.VISIBLE : View.GONE);
        grid.setVisibility(s == SETTINGS ? View.GONE : View.VISIBLE);
        empty.setVisibility(View.GONE);
        switch (s) {
            case FOLLOWING:
                title.setText("Following");
                if (!Prefs.loggedIn()) {
                    adapter.set(List.of());
                    showEmpty("Sign in under Settings to see the channels you follow.");
                } else {
                    load(() -> {
                        Twitch.Following f = Twitch.following();
                        List<Object> out = new ArrayList<>(f.live);
                        if (!f.offline.isEmpty()) {
                            out.add(new GridAdapter.Header(f.live.isEmpty() ? "Nobody you follow is live" : "Offline"));
                            for (Twitch.Channel c : f.offline) out.add(new GridAdapter.Offline(c));
                        }
                        return out;
                    }, 6, "You don't follow anyone yet.");
                }
                break;
            case LIVE:
                title.setText("Live");
                load(Twitch::topStreams, 3, "Nothing is live. That's odd.");
                break;
            case GAMES:
                title.setText("Games");
                load(Twitch::topGames, 5, "No games found.");
                break;
            case GAME:
                title.setText(gameName);
                String g = gameName;
                load(() -> Twitch.gameStreams(g), 3, "Nobody is live in " + g + ".");
                break;
            case SEARCH:
                title.setText("Search");
                adapter.set(List.of());
                break;
            case SETTINGS:
                title.setText("Settings");
                buildSettings();
                break;
            default:
                break;
        }
    }

    interface Loader { List<?> load() throws IOException; }

    private void load(Loader l, int span, String emptyText) {
        int token = ++loadToken;
        layout.setSpanCount(span);
        progress.setVisibility(View.VISIBLE);
        App.bg(() -> {
            List<?> list;
            String err = null;
            try {
                list = l.load();
            } catch (IOException e) {
                list = List.of();
                err = e.getMessage();
            }
            List<?> fin = list;
            String ferr = err;
            App.ui(() -> {
                if (token != loadToken || isDestroyed()) return;
                progress.setVisibility(View.GONE);
                adapter.set(fin);
                grid.scrollToPosition(0);
                if (ferr != null) showEmpty(ferr);
                else if (fin.isEmpty()) showEmpty(emptyText);
                if (focusAfterLoad && !fin.isEmpty()) focusContent();
                focusAfterLoad = false;
            });
        });
    }

    private void showEmpty(String text) {
        empty.setText(text);
        empty.setVisibility(View.VISIBLE);
    }

    private void focusContent() {
        if (section == SEARCH && adapter.getItemCount() == 0) { search.requestFocus(); return; }
        if (section == SETTINGS) {
            for (int i = 0; i < settingsList.getChildCount(); i++) {
                if (settingsList.getChildAt(i).isFocusable()) { settingsList.getChildAt(i).requestFocus(); break; }
            }
            return;
        }
        grid.post(() -> {
            View first = layout.findViewByPosition(0);
            if (first != null) first.requestFocus();
        });
    }

    private void runSearch() {
        String q = search.getText().toString().trim();
        if (q.isEmpty()) return;
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
        focusAfterLoad = true;
        load(() -> Twitch.search(q), 3, "No channel called \"" + q + "\".");
    }

    // ---- Opening things ----

    private void open(Object o) {
        if (o instanceof GridAdapter.Offline) { openChannelPage(o); return; }
        if (o instanceof Twitch.Stream) {
            Twitch.Stream s = (Twitch.Stream) o;
            startActivity(PlayerActivity.live(this, s.login, s.displayName, s.userId, s.title, s.game, s.viewers));
        } else if (o instanceof Twitch.Game) {
            gameName = ((Twitch.Game) o).name;
            select(GAME, true);
            focusContent();
        } else if (o instanceof Twitch.Channel) {
            Twitch.Channel c = (Twitch.Channel) o;
            if (c.stream != null) {
                startActivity(PlayerActivity.live(this, c.login, c.displayName, c.id, c.stream.title, c.stream.game, c.stream.viewers));
            } else {
                openChannelPage(c);
            }
        }
    }

    private void openChannelPage(Object o) {
        if (o instanceof GridAdapter.Offline) o = ((GridAdapter.Offline) o).channel;
        String login = null, name = null;
        if (o instanceof Twitch.Stream) { login = ((Twitch.Stream) o).login; name = ((Twitch.Stream) o).displayName; }
        if (o instanceof Twitch.Channel) { login = ((Twitch.Channel) o).login; name = ((Twitch.Channel) o).displayName; }
        if (login != null) startActivity(ChannelActivity.intent(this, login, name));
    }

    @Override
    public void onBackPressed() {
        if (section == GAME) {
            select(GAMES, true);
            navItems[GAMES].requestFocus();
            return;
        }
        View f = getCurrentFocus();
        boolean inNav = false;
        for (TextView t : navItems) if (t == f) inNav = true;
        if (!inNav) {
            navItems[section].requestFocus();
            return;
        }
        super.onBackPressed();
    }

    // ---- Settings ----

    private void buildSettings() {
        settingsList.removeAllViews();
        header("Account");
        if (Prefs.loggedIn()) {
            row(Prefs.userLogin(), "Sign out", v -> { Prefs.logout(); buildSettings(); onResume(); });
        } else {
            row("Sign in with Twitch", "", v -> startLogin());
        }
        header("Playback");
        row("Ad handling", Prefs.adBlock() ? "On" : "Off",
                v -> { Prefs.setAdBlock(!Prefs.adBlock()); buildSettings(); });
        row("Default quality", Prefs.quality() == 0 ? "Auto" : Prefs.quality() + "p",
                v -> { Prefs.setQuality(Prefs.next(Prefs.quality(), new int[]{0, 1080, 720, 480})); buildSettings(); });
        row("Playlist proxy", Prefs.proxy().isEmpty() ? "Off" : "On", v -> editProxy());
        header("Channel points");
        row("Auto-claim bonus chests", Prefs.autoClaim() ? "On" : "Off",
                v -> { Prefs.setAutoClaim(!Prefs.autoClaim()); buildSettings(); });
        header("Chat");
        row("Mode", new String[]{"Off", "Overlay", "Side panel"}[Prefs.chatMode()],
                v -> { Prefs.setChatMode((Prefs.chatMode() + 1) % 3); buildSettings(); });
        row("Width", Prefs.chatWidth() + "%",
                v -> { Prefs.setChatWidth(Prefs.next(Prefs.chatWidth(), Prefs.WIDTHS)); buildSettings(); });
        row("Overlay height", Prefs.chatHeight() == 100 ? "Full" : Prefs.chatHeight() + "%",
                v -> { Prefs.setChatHeight(Prefs.next(Prefs.chatHeight(), Prefs.HEIGHTS)); buildSettings(); });
        row("Overlay opacity", Prefs.chatOpacity() + "%",
                v -> { Prefs.setChatOpacity(Prefs.chatOpacity() >= 100 ? 20 : Prefs.chatOpacity() + 20); buildSettings(); });
        row("Text size", new String[]{"Small", "Medium", "Large"}[Prefs.chatSize()],
                v -> { Prefs.setChatSize((Prefs.chatSize() + 1) % 3); buildSettings(); });
        row("Animated emotes", Prefs.animatedEmotes() ? "On" : "Off",
                v -> { Prefs.setAnimatedEmotes(!Prefs.animatedEmotes()); buildSettings(); });
        row("7TV emotes", Prefs.emotes7tv() ? "On" : "Off", v -> { Prefs.setEmotes7tv(!Prefs.emotes7tv()); buildSettings(); });
        row("BetterTTV emotes", Prefs.emotesBttv() ? "On" : "Off", v -> { Prefs.setEmotesBttv(!Prefs.emotesBttv()); buildSettings(); });
        row("FrankerFaceZ emotes", Prefs.emotesFfz() ? "On" : "Off", v -> { Prefs.setEmotesFfz(!Prefs.emotesFfz()); buildSettings(); });
    }

    private int focusedRow = -1;

    private void header(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(getColor(R.color.purple_soft));
        t.setTextSize(14);
        t.setPadding(Util.dp(this, 12), Util.dp(this, 16), 0, Util.dp(this, 6));
        settingsList.addView(t);
    }

    private void row(String label, String value, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setBackgroundResource(R.drawable.menu_item_bg);
        r.setFocusable(true);
        r.setClickable(true);
        int p = Util.dp(this, 12);
        r.setPadding(p, p, p, p);
        TextView a = new TextView(this);
        a.setText(label);
        a.setTextSize(17);
        a.setTextColor(getColor(R.color.text));
        TextView b = new TextView(this);
        b.setText(value);
        b.setTextSize(15);
        b.setTextColor(getColorStateList(R.color.setting_value));
        b.setDuplicateParentStateEnabled(true);
        b.setGravity(Gravity.END);
        r.addView(a, new LinearLayout.LayoutParams(0, -2, 1));
        r.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
        int index = settingsList.getChildCount();
        r.setOnClickListener(v -> {
            focusedRow = index;
            l.onClick(v);
            View again = settingsList.getChildAt(focusedRow);
            if (again != null) again.requestFocus();
        });
        r.setOnFocusChangeListener((v, f) -> b.setTextColor(getColor(f ? R.color.text : R.color.text_dim)));
        settingsList.addView(r);
    }

    private void editProxy() {
        EditText e = new EditText(this);
        e.setText(Prefs.proxy());
        e.setHint("https://example.net/live/{channel}.m3u8");
        e.setSingleLine(true);
        new AlertDialog.Builder(this, R.style.LurkDialog)
                .setTitle("Playlist proxy")
                .setMessage("A URL that returns the live playlist for {channel}. Leave empty for none.")
                .setView(e)
                .setPositiveButton("Save", (d, w) -> { Prefs.setProxy(e.getText().toString()); buildSettings(); })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ---- Device-code sign-in ----

    private void startLogin() {
        android.app.Dialog dlg = new android.app.Dialog(this, R.style.LurkDialog_Bare);
        dlg.setContentView(R.layout.dialog_login);
        LinearLayout boxes = dlg.findViewById(R.id.code_boxes);
        TextView status = dlg.findViewById(R.id.status);
        View cancel = dlg.findViewById(R.id.cancel);
        cancel.setOnClickListener(v -> dlg.dismiss());
        final boolean[] cancelled = {false};
        final long[] deadline = {0};
        Runnable countdown = new Runnable() {
            @Override public void run() {
                if (cancelled[0] || deadline[0] == 0) return;
                long left = Math.max(0, (deadline[0] - System.currentTimeMillis()) / 1000);
                status.setText(left == 0 ? "The code expired. Close this and try again."
                        : "Waiting for you to approve  ·  code expires in " + left / 60 + ":" + String.format(java.util.Locale.ROOT, "%02d", left % 60));
                if (left > 0) App.uiDelayed(this, 1000);
            }
        };
        dlg.setOnDismissListener(d -> { cancelled[0] = true; App.cancelUi(countdown); });
        dlg.show();
        cancel.requestFocus();
        App.bg(() -> {
            try {
                Auth.DeviceCode code = Auth.start();
                App.ui(() -> {
                    boxes.removeAllViews();
                    for (char c : code.userCode.toCharArray()) {
                        TextView t = new TextView(this);
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Util.dp(this, 60), Util.dp(this, 80));
                        lp.setMargins(Util.dp(this, 5), 0, Util.dp(this, 5), 0);
                        t.setLayoutParams(lp);
                        t.setGravity(Gravity.CENTER);
                        t.setBackgroundResource(R.drawable.code_box);
                        t.setText(String.valueOf(c));
                        t.setTextSize(36);
                        t.setTextColor(getColor(R.color.text));
                        t.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
                        boxes.addView(t);
                    }
                    deadline[0] = System.currentTimeMillis() + code.expiresIn * 1000L;
                    countdown.run();
                });
                long end = System.currentTimeMillis() + code.expiresIn * 1000L;
                while (!cancelled[0] && System.currentTimeMillis() < end) {
                    Thread.sleep(code.interval * 1000L);
                    String token = Auth.poll(code);
                    if (token != null) {
                        Auth.finish(token);
                        App.ui(() -> {
                            cancelled[0] = true;
                            status.setTextColor(getColor(R.color.ok_green));
                            status.setText("Signed in as " + Prefs.userLogin());
                            App.uiDelayed(() -> {
                                dlg.dismiss();
                                buildSettings();
                                onResume();
                            }, 1200);
                        });
                        return;
                    }
                }
            } catch (IOException e) {
                App.ui(() -> status.setText(e.getMessage()));
            } catch (InterruptedException ignored) {
            }
        });
    }
}
