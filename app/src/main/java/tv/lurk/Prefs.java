package tv.lurk;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.SecureRandom;

/** All user settings and the stored login, in one private SharedPreferences file. */
public final class Prefs {
    public static final int CHAT_OFF = 0, CHAT_OVERLAY = 1, CHAT_SIDE = 2;

    private static SharedPreferences p;

    static void init(Context c) {
        p = c.getSharedPreferences("lurk", Context.MODE_PRIVATE);
        if (!p.contains("device_id")) {
            byte[] b = new byte[16];
            new SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            p.edit().putString("device_id", sb.toString()).apply();
        }
    }

    public static String deviceId() { return p.getString("device_id", ""); }

    // Login (device-code flow with the Android TV client id).
    public static String token() { return p.getString("token", null); }
    public static String userId() { return p.getString("user_id", null); }
    public static String userLogin() { return p.getString("user_login", null); }
    public static boolean loggedIn() { return token() != null && userId() != null; }

    public static void setLogin(String token, String userId, String login) {
        p.edit().putString("token", token).putString("user_id", userId).putString("user_login", login).apply();
    }

    public static void logout() {
        p.edit().remove("token").remove("user_id").remove("user_login").apply();
    }

    // Playback.
    public static boolean adBlock() { return p.getBoolean("ad_block", true); }
    public static void setAdBlock(boolean v) { p.edit().putBoolean("ad_block", v).apply(); }

    /** A playlist proxy URL with {channel} in it, or empty for none. */
    public static String proxy() { return p.getString("proxy", ""); }
    public static void setProxy(String v) { p.edit().putString("proxy", v == null ? "" : v.trim()).apply(); }

    /** Preferred video height, 0 for automatic. */
    public static int quality() { return p.getInt("quality", 0); }
    public static void setQuality(int h) { p.edit().putInt("quality", h).apply(); }

    // Channel points.
    public static boolean autoClaim() { return p.getBoolean("auto_claim", true); }
    public static void setAutoClaim(boolean v) { p.edit().putBoolean("auto_claim", v).apply(); }

    // Chat.
    public static int chatMode() { return p.getInt("chat_mode", CHAT_OVERLAY); }
    public static void setChatMode(int m) { p.edit().putInt("chat_mode", m).apply(); }

    /** Background opacity of the overlay chat, in percent. */
    public static int chatOpacity() { return p.getInt("chat_opacity", 60); }
    public static void setChatOpacity(int v) { p.edit().putInt("chat_opacity", v).apply(); }

    /** Chat box width, percent of the screen. */
    public static int chatWidth() { return p.getInt("chat_width", 25); }
    public static void setChatWidth(int v) { p.edit().putInt("chat_width", v).apply(); }

    /** Overlay chat height, percent of the screen, anchored to the bottom. */
    public static int chatHeight() { return p.getInt("chat_height", 100); }
    public static void setChatHeight(int v) { p.edit().putInt("chat_height", v).apply(); }

    static int next(int v, int[] steps) {
        for (int i = 0; i < steps.length; i++) if (steps[i] == v) return steps[(i + 1) % steps.length];
        return steps[0];
    }

    public static final int[] WIDTHS = {20, 25, 30, 35, 40};
    public static final int[] HEIGHTS = {100, 75, 50, 35};

    /** 0 small, 1 medium, 2 large. */
    public static int chatSize() { return p.getInt("chat_size", 0); }
    public static void setChatSize(int v) { p.edit().putInt("chat_size", v).apply(); }

    public static boolean animatedEmotes() { return p.getBoolean("animated_emotes", true); }
    public static void setAnimatedEmotes(boolean v) { p.edit().putBoolean("animated_emotes", v).apply(); }

    public static boolean emotes7tv() { return p.getBoolean("emotes_7tv", true); }
    public static void setEmotes7tv(boolean v) { p.edit().putBoolean("emotes_7tv", v).apply(); }
    public static boolean emotesBttv() { return p.getBoolean("emotes_bttv", true); }
    public static void setEmotesBttv(boolean v) { p.edit().putBoolean("emotes_bttv", v).apply(); }
    public static boolean emotesFfz() { return p.getBoolean("emotes_ffz", true); }
    public static void setEmotesFfz(boolean v) { p.edit().putBoolean("emotes_ffz", v).apply(); }

    // VOD resume positions, in milliseconds.
    public static long vodPosition(String vodId) { return p.getLong("vod_" + vodId, 0); }

    public static void setVodPosition(String vodId, long ms) {
        p.edit().putLong("vod_" + vodId, ms).apply();
    }
}
