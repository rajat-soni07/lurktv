package tv.lurk;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

import okhttp3.FormBody;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Twitch sign-in with the device-code flow: the TV shows a code, the person enters it at
 * twitch.tv/activate on a phone. No password ever touches the TV.
 */
public final class Auth {
    static final String SCOPES = "channel_read chat:read user_blocks_edit user_blocks_read user_follows_edit user_read";

    public static final class DeviceCode {
        public String deviceCode, userCode, verificationUri;
        public int interval, expiresIn;
    }

    private Auth() {}

    public static DeviceCode start() throws IOException {
        FormBody body = new FormBody.Builder()
                .add("client_id", Twitch.TV_CLIENT)
                .add("scopes", SCOPES)
                .build();
        JSONObject o = postForm("https://id.twitch.tv/oauth2/device", body);
        DeviceCode d = new DeviceCode();
        d.deviceCode = o.optString("device_code");
        d.userCode = o.optString("user_code");
        d.verificationUri = o.optString("verification_uri", "https://www.twitch.tv/activate");
        d.interval = Math.max(2, o.optInt("interval", 5));
        d.expiresIn = o.optInt("expires_in", 1800);
        if (d.deviceCode.isEmpty()) throw new IOException("Twitch did not return a sign-in code.");
        return d;
    }

    /** One poll. Returns the token once the person approved, null while still pending. */
    public static String poll(DeviceCode d) throws IOException {
        FormBody body = new FormBody.Builder()
                .add("client_id", Twitch.TV_CLIENT)
                .add("device_code", d.deviceCode)
                .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                .build();
        Request req = new Request.Builder().url("https://id.twitch.tv/oauth2/token").post(body).build();
        try (Response r = App.http().newCall(req).execute()) {
            String s = r.body() == null ? "" : r.body().string();
            JSONObject o = new JSONObject(s);
            if (r.isSuccessful()) return o.optString("access_token", null);
            String msg = o.optString("message");
            if (msg.contains("authorization_pending") || msg.contains("slow_down")) return null;
            throw new IOException("Sign-in failed: " + msg);
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** Checks a token and stores it with the account it belongs to. */
    public static void finish(String token) throws IOException {
        Request req = new Request.Builder().url("https://id.twitch.tv/oauth2/validate")
                .header("Authorization", "OAuth " + token).build();
        try (Response r = App.http().newCall(req).execute()) {
            if (!r.isSuccessful()) throw new IOException("Twitch rejected the new login (" + r.code() + ").");
            JSONObject o = new JSONObject(r.body().string());
            Prefs.setLogin(token, o.optString("user_id"), o.optString("login"));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    private static JSONObject postForm(String url, FormBody body) throws IOException {
        Request req = new Request.Builder().url(url).post(body).build();
        try (Response r = App.http().newCall(req).execute()) {
            String s = r.body() == null ? "" : r.body().string();
            if (!r.isSuccessful()) throw new IOException("Twitch returned " + r.code() + ": " + s);
            return new JSONObject(s);
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }
}
