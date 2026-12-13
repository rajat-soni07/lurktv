package tv.lurk;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.Cache;
import okhttp3.OkHttpClient;

/** Process-wide singletons: one HTTP client, one background pool, the main-thread handler. */
public final class App extends Application {
    private static App instance;

    private OkHttpClient http;
    private final ExecutorService io = Executors.newFixedThreadPool(4);
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        http = new OkHttpClient.Builder()
                .cache(new Cache(new File(getCacheDir(), "http"), 64L * 1024 * 1024))
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build();
        Prefs.init(this);
    }

    public static App get() { return instance; }

    public static OkHttpClient http() { return instance.http; }

    public static void bg(Runnable r) { instance.io.execute(r); }

    public static void ui(Runnable r) { instance.main.post(r); }

    public static void uiDelayed(Runnable r, long ms) { instance.main.postDelayed(r, ms); }

    public static void cancelUi(Runnable r) { instance.main.removeCallbacks(r); }
}
