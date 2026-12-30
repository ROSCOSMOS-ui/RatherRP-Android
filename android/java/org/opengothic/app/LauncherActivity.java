package org.opengothic.app;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.content.res.ColorStateList;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Rather RP Launcher — чистый лаунчер только для Gothic II (Rather RP).
 */
public final class LauncherActivity extends Activity {
    private static final int REQUEST_STORAGE = 6;
    private static final int REQUEST_GPU_DRIVER = 8;
    private static final String GAME_FOLDER = "Gothic2";
    private static final String DEFAULT_SERVER = "127.0.0.1:7777";
    public  static final String APP_VERSION = "1.3.0";

    private static final int COL_BG        = 0xff0b0e0f;
    private static final int COL_TEXT      = 0xffe7eceb;
    private static final int COL_MUTED     = 0xff9ab0ad;
    private static final int COL_ACCENT    = 0xff78a88c;
    private static final int COL_WARN      = 0xffc4a46c;

    private SharedPreferences prefs;
    private File external;
    private FrameLayout rootLayout;
    private TextureView bgVideoView;
    private MediaPlayer bgVideoPlayer;
    private Surface bgVideoSurface;
    private boolean bgVideoPrepared = false;
    private int bgVideoPosMs = 0;
    private int bgVideoWidth = 1280;
    private int bgVideoHeight = 720;
    private WebView webView;
    private View fallbackView;
    private EditText fallbackNickInput;
    private TextView fallbackStatusText;
    private volatile String currentNick = "Player";
    private volatile boolean serverOnline = false;
    private volatile int serverPlayers = 0;
    private volatile int serverMaxPlayers = 100;
    private volatile String serverVersion = "";
    private volatile boolean serverMaintenance = false;
    private volatile String serverUpdateMessage = "";
    private volatile boolean statusFetchInFlight = false;
    private MediaPlayer bgmPlayer;
    private boolean bgmPrepared = false;
    private boolean activityResumed = false;
    private long lastPlayClickMs = 0L;
    private boolean waitingForFolderPermission;
    private boolean askedAboutExit;

    private boolean isActivityDead() {
        if (isFinishing()) return true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            return isDestroyed();
        }
        return false;
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        external = getExternalFilesDir(null);
        if (external == null) {
            Toast.makeText(this, "Не удалось получить доступ к хранилищу устройства.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        prefs = getSharedPreferences(SteamBridge.PREFS, MODE_PRIVATE);
        String saved = sanitizeNick(prefs.getString("rather_nick", ""));
        currentNick = saved.isEmpty() ? "Player" : saved;
        SystemUi.hideBars(this);
        setContentView(buildUi());
        WorkDir.prepare(this);
        ensureFirstRunIni();
        refreshStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityResumed = true;
        SystemUi.hideBars(this);
        if (webView != null) {
            try {
                webView.onResume();
                webView.resumeTimers();
            } catch (Throwable ignored) {}
        }
        gpuDriverCrashed();
        if (external == null) return;
        WorkDir.prepare(this);
        ensureFirstRunIni();
        refreshStatus();
        fetchServerStatusAsync();
        startBgVideoIfAllowed();
        startBgmIfAllowed();
        if (waitingForFolderPermission && hasStorageAccess()) {
            waitingForFolderPermission = false;
            showFolderPicker();
        }
        checkGameExit();
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        super.onPause();
        saveCurrentNick();
        pauseBgVideo();
        pauseBgm();
        if (webView != null) {
            try {
                webView.onPause();
                webView.pauseTimers();
            } catch (Throwable ignored) {}
        }
    }

    @Override
    protected void onDestroy() {
        activityResumed = false;
        releaseBgVideo();
        if (bgVideoSurface != null) {
            try { bgVideoSurface.release(); } catch (Throwable ignored) {}
            bgVideoSurface = null;
        }
        releaseBgm();
        destroyWebViewSafely();
        super.onDestroy();
    }

    private void destroyWebViewSafely() {
        if (webView != null) {
            try {
                ViewGroup p = (ViewGroup) webView.getParent();
                if (p != null) p.removeView(webView);
            } catch (Throwable ignored) {}
            try { webView.stopLoading(); } catch (Throwable ignored) {}
            try { webView.destroy(); } catch (Throwable ignored) {}
            webView = null;
        }
    }

    private void saveCurrentNick() {
        if (prefs == null) return;
        String nick = sanitizeNick(currentNick);
        if (!nick.isEmpty()) {
            prefs.edit().putString("rather_nick", nick).apply();
        }
    }

    private static String sanitizeNick(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("[\\r\\n\\t|]", "").trim();
        if (s.length() > 28) s = s.substring(0, 28);
        return s;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private View buildUi() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(COL_BG);
        bgVideoView = createBgVideoView();
        rootLayout.addView(bgVideoView, new FrameLayout.LayoutParams(-1, -1));
        mountWebViewOrFallback();
        return rootLayout;
    }

    private TextureView createBgVideoView() {
        TextureView tv = new TextureView(this);
        tv.setOpaque(true);
        tv.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                if (bgVideoSurface != null) {
                    try { bgVideoSurface.release(); } catch (Throwable ignored) {}
                }
                bgVideoSurface = new Surface(surface);
                applyBgVideoCrop(width, height);
                startBgVideoIfAllowed();
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                applyBgVideoCrop(width, height);
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                releaseBgVideo();
                if (bgVideoSurface != null) {
                    try { bgVideoSurface.release(); } catch (Throwable ignored) {}
                    bgVideoSurface = null;
                }
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
        });
        return tv;
    }

    private void applyBgVideoCrop(int viewW, int viewH) {
        if (bgVideoView == null || viewW <= 0 || viewH <= 0 || bgVideoWidth <= 0 || bgVideoHeight <= 0) return;
        float viewRatio = (float) viewW / (float) viewH;
        float videoRatio = (float) bgVideoWidth / (float) bgVideoHeight;
        float scaleX = 1.0f;
        float scaleY = 1.0f;
        if (videoRatio > viewRatio) {
            scaleX = videoRatio / viewRatio;
        } else {
            scaleY = viewRatio / videoRatio;
        }
        Matrix m = new Matrix();
        m.setScale(scaleX, scaleY, viewW * 0.5f, viewH * 0.5f);
        bgVideoView.setTransform(m);
    }

    private void startBgVideoIfAllowed() {
        if (!activityResumed || isActivityDead()) return;
        if (bgVideoSurface == null || !bgVideoSurface.isValid()) return;
        try {
            if (bgVideoPlayer != null) {
                try { bgVideoPlayer.setSurface(bgVideoSurface); } catch (Throwable ignored) {}
                if (bgVideoPrepared && !bgVideoPlayer.isPlaying()) {
                    bgVideoPlayer.start();
                }
                return;
            }
            bgVideoPrepared = false;
            MediaPlayer mp = new MediaPlayer();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build());
            }
            boolean loaded = false;
            try (AssetFileDescriptor afd = getAssets().openFd("launcher/assets/bg_loop.mp4")) {
                mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
                loaded = true;
            } catch (Throwable ignored) {}

            if (!loaded) {
                File cached = new File(getCacheDir(), "rather_bg_loop_v17.mp4");
                if (!cached.exists() || cached.length() < 65536) {
                    try (InputStream in = getAssets().open("launcher/assets/bg_loop.mp4");
                         FileOutputStream out = new FileOutputStream(cached)) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                }
                mp.setDataSource(cached.getAbsolutePath());
            }

            mp.setSurface(bgVideoSurface);
            mp.setLooping(true);
            mp.setVolume(0.95f, 0.95f);
            mp.setOnVideoSizeChangedListener((player, w, h) -> {
                if (w > 0 && h > 0) {
                    bgVideoWidth = w;
                    bgVideoHeight = h;
                    if (bgVideoView != null) {
                        applyBgVideoCrop(bgVideoView.getWidth(), bgVideoView.getHeight());
                    }
                }
            });
            mp.setOnErrorListener((player, what, extra) -> {
                releaseBgVideo();
                return true;
            });
            mp.setOnPreparedListener(player -> {
                bgVideoPrepared = true;
                if (bgVideoView != null) {
                    applyBgVideoCrop(bgVideoView.getWidth(), bgVideoView.getHeight());
                }
                if (bgVideoPosMs > 0) {
                    try {
                        int dur = player.getDuration();
                        if (dur > 0 && bgVideoPosMs < dur - 250) {
                            player.seekTo(bgVideoPosMs);
                        }
                    } catch (Throwable ignored) {}
                }
                if (activityResumed && !isActivityDead() && player == bgVideoPlayer) {
                    try { player.start(); } catch (Throwable ignored) {}
                }
            });
            bgVideoPlayer = mp;
            mp.prepareAsync();
        } catch (Throwable ignored) {
            releaseBgVideo();
        }
    }

    private void pauseBgVideo() {
        if (bgVideoPlayer != null && bgVideoPrepared) {
            try {
                bgVideoPosMs = bgVideoPlayer.getCurrentPosition();
            } catch (Throwable ignored) {}
            try {
                if (bgVideoPlayer.isPlaying()) bgVideoPlayer.pause();
            } catch (Throwable ignored) {}
        }
    }

    private void releaseBgVideo() {
        if (bgVideoPlayer != null && bgVideoPrepared) {
            try {
                bgVideoPosMs = bgVideoPlayer.getCurrentPosition();
            } catch (Throwable ignored) {}
        }
        bgVideoPrepared = false;
        if (bgVideoPlayer != null) {
            try { bgVideoPlayer.stop(); } catch (Throwable ignored) {}
            try { bgVideoPlayer.release(); } catch (Throwable ignored) {}
            bgVideoPlayer = null;
        }
    }

    private void mountWebViewOrFallback() {
        if (rootLayout == null) return;
        destroyWebViewSafely();
        if (fallbackView != null) {
            try { rootLayout.removeView(fallbackView); } catch (Throwable ignored) {}
            fallbackView = null;
        }
        fallbackNickInput = null;
        fallbackStatusText = null;
        try {
            WebView wv = new WebView(this);
            wv.setBackgroundColor(Color.TRANSPARENT);
            wv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            wv.setVerticalScrollBarEnabled(false);
            wv.setHorizontalScrollBarEnabled(false);

            WebSettings ws = wv.getSettings();
            ws.setJavaScriptEnabled(true);
            ws.setDomStorageEnabled(true);
            ws.setAllowFileAccess(true);
            ws.setAllowFileAccessFromFileURLs(true);
            ws.setCacheMode(WebSettings.LOAD_DEFAULT);
            ws.setBuiltInZoomControls(false);
            ws.setDisplayZoomControls(false);
            ws.setTextZoom(100);

            wv.addJavascriptInterface(new LauncherJsBridge(), "RatherLauncher");
            wv.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(WebView view, String url) {
                    super.onPageFinished(view, url);
                    pushInitToWeb();
                    pushSettingsToWeb();
                    fetchServerStatusAsync();
                }

                @Override
                public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    runOnUiThread(() -> {
                        if (isActivityDead()) return;
                        mountWebViewOrFallback();
                    });
                    return true;
                }
            });
            wv.loadUrl("file:///android_asset/launcher/index.html");
            webView = wv;
            rootLayout.addView(wv, new FrameLayout.LayoutParams(-1, -1));
        } catch (Throwable ignored) {
            webView = null;
            fallbackView = buildFallbackUi();
            rootLayout.addView(fallbackView, new FrameLayout.LayoutParams(-1, -1));
        }
    }

    private View buildFallbackUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(COL_BG);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(28), dp(28), dp(28), dp(28));

        TextView title = new TextView(this);
        title.setText("RATHER RP");
        title.setTextColor(COL_TEXT);
        title.setTextSize(28f);
        title.setTypeface(loadFont(true));
        title.setGravity(Gravity.CENTER);
        box.addView(title);

        fallbackStatusText = new TextView(this);
        fallbackStatusText.setTextColor(COL_MUTED);
        fallbackStatusText.setTextSize(14f);
        fallbackStatusText.setPadding(0, dp(8), 0, dp(16));
        fallbackStatusText.setGravity(Gravity.CENTER);
        box.addView(fallbackStatusText);

        fallbackNickInput = new EditText(this);
        fallbackNickInput.setSingleLine(true);
        fallbackNickInput.setText(currentNick);
        fallbackNickInput.setHint("Никнейм");
        fallbackNickInput.setTextColor(COL_TEXT);
        fallbackNickInput.setHintTextColor(COL_MUTED);
        fallbackNickInput.setFilters(new InputFilter[] { new InputFilter.LengthFilter(28) });
        fallbackNickInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                currentNick = sanitizeNick(s != null ? s.toString() : "");
            }
        });
        LinearLayout.LayoutParams nickLp = new LinearLayout.LayoutParams(dp(280), ViewGroup.LayoutParams.WRAP_CONTENT);
        nickLp.bottomMargin = dp(12);
        box.addView(fallbackNickInput, nickLp);

        Button playBtn = new Button(this);
        playBtn.setText("ИГРАТЬ");
        playBtn.setOnClickListener(v -> launchGame(fallbackNickInput != null ? fallbackNickInput.getText().toString() : currentNick));
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(dp(280), ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.bottomMargin = dp(8);
        box.addView(playBtn, btnLp);

        Button folderBtn = new Button(this);
        folderBtn.setText("ВЫБРАТЬ ПАПКУ GOTHIC II");
        folderBtn.setOnClickListener(v -> pickFolder());
        box.addView(folderBtn, btnLp);

        Button settingsBtn = new Button(this);
        settingsBtn.setText("НАСТРОЙКИ");
        settingsBtn.setOnClickListener(v -> showSettingsDialog());
        box.addView(settingsBtn, btnLp);

        scroll.addView(box);
        updateFallbackStatus();
        return scroll;
    }

    private void updateFallbackStatus() {
        if (fallbackStatusText == null) return;
        runOnUiThread(() -> {
            if (fallbackStatusText == null) return;
            String folder = isInstallation(gameRoot()) ? "Папка Gothic II найдена" : "Папка Gothic II не выбрана";
            String srv = serverOnline ? ("Сервер онлайн: " + serverPlayers + "/" + serverMaxPlayers) : "Сервер офлайн";
            String safe = isSafeModeEnabled() ? " • Безопасный режим" : "";
            fallbackStatusText.setText(folder + " • " + srv + safe);
        });
    }

    private String buildInitJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("clientVersion", APP_VERSION);
            o.put("nick", currentNick);
            o.put("folderReady", isInstallation(gameRoot()));
            return o.toString();
        } catch (Throwable ignored) {
            return "{}";
        }
    }

    private String buildSettingsJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("safeMode", isSafeModeEnabled());
            int rawRes = readIniInt("MOBILE", "resolution", 50);
            o.put("resolution", (rawRes == 25 || rawRes == 50 || rawRes == 75 || rawRes == 100) ? rawRes : 50);
            o.put("sightValue", Math.max(0, Math.min(14, readIniInt("PERFORMANCE", "sightValue", 4))));
            o.put("zVobFarClipZScale", readIniFloat("ENGINE", "zVobFarClipZScale", 1.0f));
            o.put("texDetailIndex", readIniFloat("INTERNAL", "texDetailIndex", 1.0f));
            o.put("shadows", sanitizeShadow(readIniInt("MOBILE", "shadows", 256)));
            int rawFps = readIniInt("MOBILE", "fps", 30);
            o.put("fps", (rawFps == 30 || rawFps == 45 || rawFps == 60) ? rawFps : 30);
            o.put("effects", readIniInt("MOBILE", "effects", 0) != 0 ? 1 : 0);
            o.put("reflections", readIniInt("MOBILE", "reflections", 1) != 0 ? 1 : 0);
            o.put("zEnvMappingEnabled", readIniInt("ENGINE", "zEnvMappingEnabled", 1) != 0 ? 1 : 0);
            o.put("zCloudShadowScale", readIniInt("ENGINE", "zCloudShadowScale", 0) != 0 ? 1 : 0);
            o.put("zWindEnabled", readIniInt("ENGINE", "zWindEnabled", 1) != 0 ? 1 : 0);
            o.put("zWaterAniEnabled", readIniInt("ENGINE", "zWaterAniEnabled", 1) != 0 ? 1 : 0);
            o.put("zFogRadial", readIniInt("RENDERER_D3D", "zFogRadial", 1) != 0 ? 1 : 0);
            o.put("rain", Math.max(0, Math.min(3, readIniInt("MOBILE", "rain", 2))));
            o.put("wetground", Math.max(0, Math.min(2, readIniInt("MOBILE", "wetground", 2))));
            o.put("zVidBrightness", readIniFloat("VIDEO", "zVidBrightness", 0.5f));
            o.put("zVidGamma", readIniFloat("VIDEO", "zVidGamma", 0.5f));
            o.put("subTitles", readIniInt("GAME", "subTitles", 1) != 0 ? 1 : 0);
            o.put("subTitlesPlayer", readIniInt("GAME", "subTitlesPlayer", 1) != 0 ? 1 : 0);
            int rawCsz = readIniInt("MOBILE", "chatsize", 100);
            o.put("chatsize", (rawCsz >= 70 && rawCsz <= 150) ? rawCsz : 100);
            int rawBtn = readIniInt("MOBILE", "buttons", 120);
            o.put("buttons", (rawBtn >= 60 && rawBtn <= 140) ? rawBtn : 120);
            int rawOpa = readIniInt("MOBILE", "opacity", 100);
            o.put("opacity", (rawOpa >= 20 && rawOpa <= 100) ? rawOpa : 100);
            int rawSens = readIniInt("MOBILE", "sensitivity", 100);
            o.put("sensitivity", (rawSens >= 60 && rawSens <= 180) ? rawSens : 100);
            o.put("vibration", readIniInt("MOBILE", "vibration", 1) != 0 ? 1 : 0);
            int rawGui = readIniInt("MOBILE", "gui", 100);
            o.put("gui", (rawGui >= 60 && rawGui <= 160) ? rawGui : 100);
            int rawDlg = readIniInt("MOBILE", "dialogsize", 90);
            o.put("dialogsize", (rawDlg >= 50 && rawDlg <= 150) ? rawDlg : 90);
            o.put("strafe", readIniInt("MOBILE", "strafe", 1) != 0 ? 1 : 0);
            o.put("autolock", readIniInt("MOBILE", "autolock", 0) != 0 ? 1 : 0);
            o.put("soundEnabled", readIniInt("SOUND", "soundEnabled", 1) != 0 ? 1 : 0);
            o.put("soundVolume", Math.round(Math.max(0f, Math.min(1f, readIniFloat("SOUND", "soundVolume", 0.5f))) * 100f));
            o.put("musicEnabled", readIniInt("SOUND", "musicEnabled", 1) != 0 ? 1 : 0);
            o.put("musicVolume", Math.round(Math.max(0f, Math.min(1f, readIniFloat("SOUND", "musicVolume", 0.5f))) * 100f));
            o.put("server", prefs != null ? prefs.getString("rather_server", DEFAULT_SERVER) : DEFAULT_SERVER);
            File root = gameRoot();
            boolean ready = isInstallation(root);
            o.put("folderReady", ready);
            o.put("folderPath", ready && root != null ? root.getAbsolutePath() : "Не выбрана");
            boolean gpuSup = GpuDriver.supported();
            GpuDriver.Driver sel = gpuSup ? GpuDriver.selected(this) : null;
            o.put("gpuDriverSupported", gpuSup);
            o.put("gpuDriverTitle", sel != null ? sel.title() : "Драйвер телефона (по умолчанию)");
            return o.toString();
        } catch (Throwable ignored) {
            return "{}";
        }
    }

    private void pushSettingsToWeb() {
        final WebView wv = webView;
        if (wv == null) return;
        final String js = "window.RatherUI && window.RatherUI.applySettings(" + JSONObject.quote(buildSettingsJson()) + ");";
        runOnUiThread(() -> {
            if (webView != null && !isActivityDead()) {
                try { webView.evaluateJavascript(js, null); } catch (Throwable ignored) {}
            }
        });
    }

    private String buildServerStatusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("online", serverOnline);
            o.put("players", serverPlayers);
            o.put("maxPlayers", serverMaxPlayers);
            o.put("serverVersion", serverVersion);
            o.put("maintenance", serverMaintenance);
            o.put("updateMessage", serverUpdateMessage);
            return o.toString();
        } catch (Throwable ignored) {
            return "{\"online\":false}";
        }
    }

    private void pushInitToWeb() {
        updateFallbackStatus();
        final WebView wv = webView;
        if (wv == null) return;
        final String js = "window.RatherUI && window.RatherUI.applyInit(" + JSONObject.quote(buildInitJson()) + ");";
        runOnUiThread(() -> {
            if (webView != null && !isActivityDead()) {
                try { webView.evaluateJavascript(js, null); } catch (Throwable ignored) {}
            }
        });
    }

    private void pushServerStatusToWeb() {
        updateFallbackStatus();
        final WebView wv = webView;
        if (wv == null) return;
        final String js = "window.RatherUI && window.RatherUI.applyServerStatus(" + JSONObject.quote(buildServerStatusJson()) + ");";
        runOnUiThread(() -> {
            if (webView != null && !isActivityDead()) {
                try { webView.evaluateJavascript(js, null); } catch (Throwable ignored) {}
            }
        });
    }

    private void refreshStatus() {
        if (external == null) return;
        pushInitToWeb();
    }

    private void fetchServerStatusAsync() {
        if (prefs == null || statusFetchInFlight) return;
        statusFetchInFlight = true;
        final String srv = prefs.getString("rather_server", DEFAULT_SERVER).trim();
        new Thread(() -> {
            String host = srv.isEmpty() ? DEFAULT_SERVER : srv;
            int port = 7777;
            int colon = host.lastIndexOf(':');
            if (colon > 0 && colon < host.length() - 1) {
                try { port = Integer.parseInt(host.substring(colon + 1).trim()); } catch (NumberFormatException ignored) {}
                host = host.substring(0, colon).trim();
            }
            if (host.isEmpty()) host = "127.0.0.1";
            if (port < 1 || port > 65535) port = 7777;
            boolean ok = false;
            int players = 0;
            int maxP = 100;
            String sVer = "";
            boolean maint = false;
            String updMsg = "";
            Socket sock = null;
            try {
                sock = new Socket();
                sock.connect(new InetSocketAddress(host, port), 2200);
                sock.setSoTimeout(2200);
                OutputStream out = sock.getOutputStream();
                out.write("{\"t\":\"status_req\"}\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
                BufferedReader br = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
                String line = br.readLine();
                if (line != null && !line.trim().isEmpty()) {
                    JSONObject res = new JSONObject(line.trim());
                    if ("status_res".equals(res.optString("t"))) {
                        ok = true;
                        players = res.optInt("online", 0);
                        maxP = res.optInt("maxPlayers", 100);
                        sVer = res.optString("appVersion", "").trim();
                        maint = res.optBoolean("maintenance", false);
                        updMsg = res.optString("updateMessage", "");
                    }
                }
            } catch (Throwable ignored) {
                ok = false;
            } finally {
                if (sock != null) {
                    try { sock.close(); } catch (Throwable ignored) {}
                }
            }
            serverOnline = ok;
            serverPlayers = players;
            serverMaxPlayers = maxP;
            serverVersion = sVer;
            serverMaintenance = maint;
            serverUpdateMessage = updMsg;
            statusFetchInFlight = false;
            pushServerStatusToWeb();
        }, "RatherStatusProbe").start();
    }

    private final class LauncherJsBridge {
        @JavascriptInterface
        public String getInitialState() {
            return buildInitJson();
        }

        @JavascriptInterface
        public String getSettingsJson() {
            return buildSettingsJson();
        }

        @JavascriptInterface
        public String setSetting(String section, String key, String value) {
            if (section == null || key == null || value == null) return buildSettingsJson();
            String sec = section.trim();
            String k = key.trim();
            String v = value.trim();
            boolean isGfx = "PERFORMANCE".equalsIgnoreCase(sec)
                    || "ENGINE".equalsIgnoreCase(sec)
                    || "INTERNAL".equalsIgnoreCase(sec)
                    || "RENDERER_D3D".equalsIgnoreCase(sec)
                    || ("MOBILE".equalsIgnoreCase(sec) && (
                        "resolution".equalsIgnoreCase(k)
                        || "shadows".equalsIgnoreCase(k)
                        || "effects".equalsIgnoreCase(k)
                        || "fps".equalsIgnoreCase(k)
                        || "reflections".equalsIgnoreCase(k)
                        || "rain".equalsIgnoreCase(k)
                        || "wetground".equalsIgnoreCase(k)));
            if (isGfx && isSafeModeEnabled()) {
                writeIniInt("MOBILE", "version", 12);
                writeIniInt("MOBILE", "safemode", 0);
            }
            writeIniStr(sec, k, v);
            updateFallbackStatus();
            return buildSettingsJson();
        }

        @JavascriptInterface
        public String setSafeMode(boolean enable) {
            applySafeMode(enable);
            return buildSettingsJson();
        }

        @JavascriptInterface
        public String saveServer(String rawServer) {
            String srv = rawServer != null ? rawServer.trim() : "";
            if (!srv.isEmpty() && prefs != null) {
                prefs.edit().putString("rather_server", srv).apply();
                fetchServerStatusAsync();
            }
            return buildSettingsJson();
        }

        @JavascriptInterface
        public void openGpuDriver() {
            runOnUiThread(LauncherActivity.this::showGpuDriver);
        }

        @JavascriptInterface
        public void openMods() {
            runOnUiThread(() -> startActivity(new Intent(LauncherActivity.this, ModsActivity.class)));
        }

        @JavascriptInterface
        public void setNick(String raw) {
            String clean = sanitizeNick(raw);
            currentNick = clean;
            if (prefs != null && !clean.isEmpty()) {
                prefs.edit().putString("rather_nick", clean).apply();
            }
        }

        @JavascriptInterface
        public void pickFolder() {
            runOnUiThread(LauncherActivity.this::pickFolder);
        }

        @JavascriptInterface
        public void openSettings() {
            runOnUiThread(LauncherActivity.this::showSettingsDialog);
        }

        @JavascriptInterface
        public void refreshStatus() {
            fetchServerStatusAsync();
        }

        @JavascriptInterface
        public void play(String rawNick) {
            runOnUiThread(() -> launchGame(rawNick));
        }
    }

    private void startBgmIfAllowed() {
        if (!activityResumed || isActivityDead()) return;
        try {
            if (bgmPlayer != null) {
                if (bgmPrepared && !bgmPlayer.isPlaying()) {
                    bgmPlayer.start();
                }
                return;
            }
            bgmPrepared = false;
            MediaPlayer mp = new MediaPlayer();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build());
            }
            boolean loaded = false;
            try (AssetFileDescriptor afd = getAssets().openFd("launcher/assets/bgm.ogg")) {
                mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
                loaded = true;
            } catch (Throwable ignored) {}

            if (!loaded) {
                File cached = new File(getCacheDir(), "rather_launcher_bgm.ogg");
                if (!cached.exists() || cached.length() < 1024) {
                    try (InputStream in = getAssets().open("launcher/assets/bgm.ogg");
                         FileOutputStream out = new FileOutputStream(cached)) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                }
                mp.setDataSource(cached.getAbsolutePath());
            }

            mp.setLooping(true);
            mp.setVolume(0.15f, 0.15f);
            mp.setOnErrorListener((player, what, extra) -> {
                releaseBgm();
                return true;
            });
            mp.setOnPreparedListener(player -> {
                bgmPrepared = true;
                if (activityResumed && !isActivityDead() && player == bgmPlayer) {
                    try { player.start(); } catch (Throwable ignored) {}
                }
            });
            bgmPlayer = mp;
            mp.prepareAsync();
        } catch (Throwable ignored) {
            releaseBgm();
        }
    }

    private void pauseBgm() {
        if (bgmPlayer != null && bgmPrepared) {
            try {
                if (bgmPlayer.isPlaying()) bgmPlayer.pause();
            } catch (Throwable ignored) {}
        }
    }

    private void releaseBgm() {
        bgmPrepared = false;
        if (bgmPlayer != null) {
            try { bgmPlayer.stop(); } catch (Throwable ignored) {}
            try { bgmPlayer.release(); } catch (Throwable ignored) {}
            bgmPlayer = null;
        }
    }

    private File gameRoot() {
        return GameRoots.of(this, external, GAME_FOLDER);
    }

    private static boolean isInstallation(File dir) {
        return dir != null && GameRoots.isInstallation(dir);
    }

    private static File resolveInstallationDir(File dir) {
        if (dir == null) return null;
        if (isInstallation(dir)) return dir;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File c : children) {
                if (c != null && c.isDirectory() && !c.isHidden() && isInstallation(c)) {
                    return c;
                }
            }
        }
        return null;
    }

    private void launchGame(String rawNick) {
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastPlayClickMs < 1200L) return;
        lastPlayClickMs = nowMs;
        String nick = sanitizeNick(rawNick != null ? rawNick : currentNick);
        if (nick.isEmpty()) {
            Toast.makeText(this, "Введи никнейм перед входом", Toast.LENGTH_SHORT).show();
            return;
        }
        currentNick = nick;

        if (!serverOnline) {
            Toast.makeText(this, "Сервер сейчас недоступен. Попробуйте позже.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (serverOnline && serverMaintenance) {
            themedDialog("Технические работы")
                    .setMessage("На сервере Rather RP сейчас идут технические работы. Попробуйте зайти позже.")
                    .setPositiveButton("Ок", null)
                    .show();
            return;
        }
        if (serverOnline && !serverVersion.isEmpty() && !APP_VERSION.equals(serverVersion)) {
            String msg = !serverUpdateMessage.isEmpty()
                    ? serverUpdateMessage + "\n\nВаша версия: " + APP_VERSION + "\nАктуальная версия: " + serverVersion
                    : "Требуется обновление приложения Rather RP.\n\nВаша версия: " + APP_VERSION + "\nАктуальная версия: " + serverVersion;
            themedDialog("Требуется обновление")
                    .setMessage(msg)
                    .setPositiveButton("Понятно", null)
                    .show();
            return;
        }
        String srv = prefs.getString("rather_server", DEFAULT_SERVER).trim();
        if (srv.isEmpty()) srv = DEFAULT_SERVER;
        prefs.edit()
                .putString("rather_nick", nick)
                .putString("rather_server", srv)
                .putInt("game", 1)
                .putLong("started", System.currentTimeMillis())
                .commit();

        File rootDir = gameRoot();
        if (!isInstallation(rootDir)) {
            Toast.makeText(this, "Сначала выбери папку Gothic II", Toast.LENGTH_LONG).show();
            pickFolder();
            return;
        }

        final String engineSrv = resolveHostToIpv4(srv);
        File workDir = WorkDir.forGame(this, GAME_FOLDER, rootDir);
        writeRatherConfig(workDir, nick, engineSrv);
        // На случай если движок читает WorkDir.current(this)
        File curWorkDir = WorkDir.current(this);
        if (curWorkDir != null && !curWorkDir.equals(workDir)) {
            writeRatherConfig(curWorkDir, nick, engineSrv);
        }

        Texts.writeGameLanguage(new File(external, GAME_FOLDER), Texts.steamLanguage(), false);
        String path = GameRoots.gameTxt(this, GAME_FOLDER);
        try {
            GameRoots.writeGameTxt(external, path, "-", workDir);
        } catch (IOException ignored) {}

        ensureFirstRunIni();
        File activeIni = iniFile();
        try {
            File launchJson = new File(getFilesDir(), "rather_launch.json");
            String payload = "{\"nick\":\"" + jsonEsc(nick) + "\",\"server\":\"" + jsonEsc(engineSrv)
                    + "\",\"ini\":\"" + jsonEsc(activeIni.getAbsolutePath()) + "\"}\n";
            try (FileOutputStream out = new FileOutputStream(launchJson)) {
                out.write(payload.getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {}

        Intent gameIntent = new Intent(this, GameActivity.class);
        gameIntent.putExtra("rather_nick", nick);
        gameIntent.putExtra("rather_server", engineSrv);
        gameIntent.putExtra("rather_ini_path", activeIni.getAbsolutePath());
        pauseBgVideo();
        pauseBgm();
        startActivity(gameIntent);
    }

    private static String resolveHostToIpv4(String rawSrv) {
        if (rawSrv == null || rawSrv.isEmpty()) return DEFAULT_SERVER;
        String s = rawSrv.trim();
        if (s.startsWith("tcp://")) s = s.substring(6);
        String host = s;
        String portPart = "";
        int colon = s.lastIndexOf(':');
        if (colon > 0 && colon < s.length() - 1) {
            host = s.substring(0, colon).trim();
            portPart = s.substring(colon);
        }
        if (host.matches("\\d+\\.\\d+\\.\\d+\\.\\d+")) return host + portPart;
        final String targetHost = host;
        final String[] resolved = {targetHost};
        Thread t = new Thread(() -> {
            try {
                InetAddress addr = InetAddress.getByName(targetHost);
                if (addr != null && addr.getHostAddress() != null && !addr.getHostAddress().isEmpty()) {
                    resolved[0] = addr.getHostAddress();
                }
            } catch (Throwable ignored) {}
        }, "RatherDnsResolve");
        t.start();
        try { t.join(1400); } catch (InterruptedException ignored) {}
        return resolved[0] + portPart;
    }

    private static String jsonEsc(String v) {
        return v.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /**
     * Записывает никнейм и адрес сервера прямо в storage/coop.json (откуда читает QuickJS storage.get)
     * и дублирует в coop_config.json для надёжности.
     */
    private void writeRatherConfig(File workDir, String nick, String server) {
        if (workDir == null) return;
        String host = server;
        int port = 7777;
        int colon = server.lastIndexOf(':');
        if (colon > 0 && colon < server.length() - 1) {
            host = server.substring(0, colon).trim();
            try {
                port = Integer.parseInt(server.substring(colon + 1).trim());
            } catch (NumberFormatException ignored) {
                port = 7777;
            }
        }
        String fullSrv = host + ":" + port;
        byte[] storageJson = (
                "{\"rather_nick\":\"" + jsonEsc(nick) + "\","
                + "\"name\":\"" + jsonEsc(nick) + "\","
                + "\"rather_server\":\"" + jsonEsc(fullSrv) + "\","
                + "\"server_ip\":\"" + jsonEsc(fullSrv) + "\","
                + "\"nick\":\"" + jsonEsc(nick) + "\","
                + "\"host\":\"" + jsonEsc(host) + "\","
                + "\"port\":" + port + ","
                + "\"app_version\":\"" + jsonEsc(APP_VERSION) + "\"}\n"
        ).getBytes(StandardCharsets.UTF_8);

        File[] targets = {
            new File(new File(workDir, "storage"), "coop.json"),
            new File(new File(workDir, "mods/storage"), "coop.json"),
            new File(workDir, "coop_config.json"),
            new File(new File(workDir, "mods/coop"), "config.json")
        };
        for (File f : targets) {
            try {
                File p = f.getParentFile();
                if (p != null && !p.exists()) p.mkdirs();
                try (FileOutputStream out = new FileOutputStream(f)) {
                    out.write(storageJson);
                }
            } catch (IOException ignored) {}
        }
        copyFontAsset(workDir, "CormorantInfant-SemiBold.ttf");
        copyFontAsset(workDir, "CormorantInfant-Bold.ttf");
    }

    private Typeface loadFont(boolean bold) {
        try {
            return Typeface.createFromAsset(getAssets(), bold ? "fonts/CormorantInfant-Bold.ttf" : "fonts/CormorantInfant-SemiBold.ttf");
        } catch (Exception ignored) {
            return Typeface.create("serif", bold ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    private void copyFontAsset(File workDir, String fileName) {
        if (workDir == null) return;
        File dst = new File(new File(workDir, "fonts"), fileName);
        if (dst.isFile() && dst.length() > 10000) return;
        try {
            File p = dst.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            try (InputStream in = getAssets().open("fonts/" + fileName);
                 FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        } catch (IOException ignored) {}
    }

    // ---- Настройки Gothic.ini

    private File iniFile() {
        return new File(WorkDir.forGame(this, GAME_FOLDER, gameRoot()), "Gothic.ini");
    }

    private String readIniStr(String section, String key, String def) {
        File f = iniFile();
        if (!f.exists()) return def;
        boolean inSec = false;
        String targetSec = "[" + section + "]";
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String t = line.trim();
                if (t.startsWith("[") && t.endsWith("]")) {
                    inSec = t.equalsIgnoreCase(targetSec);
                } else if (inSec) {
                    int eq = t.indexOf('=');
                    if (eq > 0 && t.substring(0, eq).trim().equalsIgnoreCase(key)) {
                        return t.substring(eq + 1).trim();
                    }
                }
            }
        } catch (IOException ignored) {}
        return def;
    }

    private int readIniInt(String section, String key, int def) {
        String s = readIniStr(section, key, "");
        if (s == null || s.isEmpty()) return def;
        try { return Integer.parseInt(s); } catch (NumberFormatException ignored) { return def; }
    }

    private void writeIniInt(String section, String key, int val) {
        writeIniStr(section, key, String.valueOf(val));
    }

    private void writeIniStr(String section, String key, String val) {
        File primaryIni = iniFile();
        writeIniStrToFile(primaryIni, section, key, val);
        if ("MOBILE".equalsIgnoreCase(section) && !"version".equalsIgnoreCase(key)) {
            writeIniStrToFile(primaryIni, "MOBILE", "version", "12");
        }
        File cur = WorkDir.current(this);
        File primary = primaryIni.getParentFile();
        if (cur != null && primary != null && !cur.equals(primary)) {
            File altIni = new File(cur, "Gothic.ini");
            writeIniStrToFile(altIni, section, key, val);
            if ("MOBILE".equalsIgnoreCase(section) && !"version".equalsIgnoreCase(key)) {
                writeIniStrToFile(altIni, "MOBILE", "version", "12");
            }
        }
    }

    private void writeIniStrToFile(File f, String section, String key, String val) {
        List<String> lines = new ArrayList<>();
        if (f.exists()) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) lines.add(line);
            } catch (IOException ignored) {}
        }
        String targetSec = "[" + section + "]";
        int secIdx = -1;
        boolean inSec = false;
        boolean updated = false;
        for (int i = 0; i < lines.size(); ++i) {
            String t = lines.get(i).trim();
            if (t.startsWith("[") && t.endsWith("]")) {
                if (t.equalsIgnoreCase(targetSec)) {
                    inSec = true;
                    secIdx = i;
                } else {
                    if (inSec && !updated) {
                        lines.add(i, key + "=" + val);
                        updated = true;
                        break;
                    }
                    inSec = false;
                }
            } else if (inSec) {
                int eq = t.indexOf('=');
                if (eq > 0 && t.substring(0, eq).trim().equalsIgnoreCase(key)) {
                    lines.set(i, key + "=" + val);
                    updated = true;
                    break;
                }
            }
        }
        if (!updated) {
            if (secIdx >= 0) {
                lines.add(secIdx + 1, key + "=" + val);
            } else {
                if (!lines.isEmpty()) lines.add("");
                lines.add(targetSec);
                lines.add(key + "=" + val);
            }
        }
        try {
            File p = f.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            StringBuilder sb = new StringBuilder();
            for (String l : lines) sb.append(l).append("\n");
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {}
    }

    private boolean isLowRamDevice() {
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT && am.isLowRamDevice()) {
                    return true;
                }
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                if (mi.totalMem > 0 && mi.totalMem <= 4800L * 1024L * 1024L) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private boolean isSafeModeEnabled() {
        return readIniInt("MOBILE", "safemode", 0) != 0;
    }

    private void applySafeMode(boolean enable) {
        if (enable) {
            writeIniInt("MOBILE", "version", 12);
            writeIniInt("MOBILE", "safemode", 1);
            writeIniInt("MOBILE", "resolution", 25);
            writeIniInt("MOBILE", "shadows", 0);
            writeIniInt("MOBILE", "effects", 0);
            writeIniInt("MOBILE", "fps", 30);
            writeIniInt("MOBILE", "reflections", 0);
            writeIniInt("MOBILE", "rain", 0);
            writeIniInt("MOBILE", "wetground", 0);
            writeIniInt("PERFORMANCE", "sightValue", 1);
            writeIniStr("ENGINE", "zVobFarClipZScale", "0.4");
            writeIniInt("ENGINE", "zEnvMappingEnabled", 0);
            writeIniInt("ENGINE", "zCloudShadowScale", 0);
            writeIniInt("ENGINE", "zWaterAniEnabled", 0);
            writeIniInt("ENGINE", "zWindEnabled", 0);
            writeIniInt("RENDERER_D3D", "zFogRadial", 0);
            writeIniStr("INTERNAL", "texDetailIndex", "0.25");
            writeIniInt("GAME", "playLogoVideos", 0);
        } else {
            writeIniInt("MOBILE", "version", 12);
            writeIniInt("MOBILE", "safemode", 0);
            writeIniInt("MOBILE", "resolution", 50);
            writeIniInt("MOBILE", "shadows", 256);
            writeIniInt("MOBILE", "effects", 0);
            writeIniInt("MOBILE", "fps", 30);
            writeIniInt("MOBILE", "reflections", 1);
            writeIniInt("MOBILE", "rain", 2);
            writeIniInt("MOBILE", "wetground", 2);
            writeIniInt("PERFORMANCE", "sightValue", 4);
            writeIniStr("ENGINE", "zVobFarClipZScale", "1.0");
            writeIniInt("ENGINE", "zEnvMappingEnabled", 1);
            writeIniInt("ENGINE", "zCloudShadowScale", 1);
            writeIniInt("ENGINE", "zWaterAniEnabled", 1);
            writeIniInt("ENGINE", "zWindEnabled", 1);
            writeIniInt("RENDERER_D3D", "zFogRadial", 1);
            writeIniStr("INTERNAL", "texDetailIndex", "1.0");
            writeIniInt("GAME", "playLogoVideos", 0);
        }
        updateFallbackStatus();
    }

    private void ensureFirstRunIni() {
        try {
            if (external == null || !isInstallation(gameRoot())) return;
            File f = iniFile();
            if (f.exists() && f.length() > 16) return;
            if (isLowRamDevice()) {
                applySafeMode(true);
            } else {
                writeIniInt("MOBILE", "version", 12);
            writeIniInt("MOBILE", "safemode", 0);
                writeIniInt("MOBILE", "resolution", 50);
                writeIniInt("MOBILE", "shadows", 256);
                writeIniInt("MOBILE", "effects", 0);
                writeIniInt("MOBILE", "fps", 30);
                writeIniInt("GAME", "playLogoVideos", 0);
            }
        } catch (Throwable ignored) {}
    }

    private AlertDialog.Builder themedDialog(String title) {
        return new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title);
    }

    private void showSettingsDialog() {
        if (isActivityDead()) return;
        final boolean safe = isSafeModeEnabled();
        final String[] items = {
            "Безопасный режим: " + (safe ? "ВКЛ (мин. графика)" : "Выкл"),
            "Графика и мир (ориг. + порт)",
            "Игра, субтитры и управление",
            "Звук и музыка",
            "Папка Gothic II",
            "Драйвер GPU",
            "Для разработчиков (Тест)"
        };
        themedDialog("Настройки Rather")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        boolean next = !safe;
                        applySafeMode(next);
                        Toast.makeText(this, next
                                ? "Безопасный режим включён: графика максимально снижена для стабильного запуска."
                                : "Безопасный режим выключен: восстановлены стандартные настройки.", Toast.LENGTH_LONG).show();
                        showSettingsDialog();
                    }
                    else if (which == 1) showGraphicsSettings();
                    else if (which == 2) showControlsSettings();
                    else if (which == 3) showAudioSettings();
                    else if (which == 4) pickFolder();
                    else if (which == 5) showGpuDriver();
                    else if (which == 6) showDevSettings();
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private static int sanitizeShadow(int v) {
        if (v == 0 || v == 128 || v == 256 || v == 512 || v == 1024 || v == 2048) return v;
        if (v == 1) return 256;
        if (v == 2) return 512;
        if (v == 3) return 1024;
        return 256;
    }

    private static String shadowLabel(int v) {
        switch (sanitizeShadow(v)) {
            case 0:    return "Выкл";
            case 128:  return "Мин. (128)";
            case 256:  return "Низкие (256)";
            case 512:  return "Средние (512)";
            case 1024: return "Высокие (1024)";
            case 2048: return "Ультра (2048)";
            default:   return "Низкие (256)";
        }
    }

    private static int nextShadow(int v) {
        switch (sanitizeShadow(v)) {
            case 0:    return 128;
            case 128:  return 256;
            case 256:  return 512;
            case 512:  return 1024;
            case 1024: return 2048;
            default:   return 0;
        }
    }

    private float readIniFloat(String section, String key, float defVal) {
        String s = readIniStr(section, key, "");
        if (s == null || s.isEmpty()) return defVal;
        try { return Float.parseFloat(s.trim()); } catch (NumberFormatException e) { return defVal; }
    }

    private static String sightLabel(int v) {
        return Math.max(20, Math.min(300, 20 + v * 20)) + "%";
    }

    private static int nextSight(int v) {
        int[] steps = {1, 2, 4, 6, 8, 11, 14};
        for (int s : steps) if (s > v) return s;
        return steps[0];
    }

    private static String texLabel(float v) {
        if (v <= 0.35f) return "Низкое";
        if (v <= 0.62f) return "Среднее";
        if (v <= 0.87f) return "Высокое";
        return "Оригинал";
    }

    private static String nextTex(float v) {
        if (v <= 0.35f) return "0.5";
        if (v <= 0.62f) return "0.75";
        if (v <= 0.87f) return "1.0";
        return "0.25";
    }

    private static String vobDistLabel(float v) {
        if (v <= 0.55f) return "Мин. (40%)";
        if (v <= 0.85f) return "Низк. (70%)";
        if (v <= 1.25f) return "Норм. (100%)";
        if (v <= 1.75f) return "Высок. (150%)";
        return "Ультра (200%)";
    }

    private static String nextVobDist(float v) {
        if (v <= 0.55f) return "0.7";
        if (v <= 0.85f) return "1.0";
        if (v <= 1.25f) return "1.5";
        if (v <= 1.75f) return "2.0";
        return "0.4";
    }

    private static String nextTone(float v) {
        if (v < 0.40f) return "0.45";
        if (v < 0.48f) return "0.50";
        if (v < 0.55f) return "0.60";
        if (v < 0.65f) return "0.70";
        return "0.35";
    }

    private void showGraphicsSettings() {
        if (isActivityDead()) return;
        final boolean safe = isSafeModeEnabled();
        final int rawRes   = readIniInt("MOBILE", "resolution", 50);
        final int res      = (rawRes == 25 || rawRes == 50 || rawRes == 75 || rawRes == 100) ? rawRes : 50;
        final int sh       = sanitizeShadow(readIniInt("MOBILE", "shadows", 256));
        final int ssao     = readIniInt("MOBILE", "effects", 0);
        final int rawFps   = readIniInt("MOBILE", "fps", 30);
        final int fps      = (rawFps == 30 || rawFps == 45 || rawFps == 60) ? rawFps : 30;
        final int refl     = readIniInt("MOBILE", "reflections", 1);
        final int rain     = readIniInt("MOBILE", "rain", 2);
        final int wet      = readIniInt("MOBILE", "wetground", 2);
        final int sight    = Math.max(0, Math.min(14, readIniInt("PERFORMANCE", "sightValue", 4)));
        final float vobD   = readIniFloat("ENGINE", "zVobFarClipZScale", 1.0f);
        final float texQ   = readIniFloat("INTERNAL", "texDetailIndex", 1.0f);
        final int envMap   = readIniInt("ENGINE", "zEnvMappingEnabled", 1);
        final int cloudSh  = readIniInt("ENGINE", "zCloudShadowScale", 0);
        final int wind     = readIniInt("ENGINE", "zWindEnabled", 1);
        final int sunRays  = readIniInt("RENDERER_D3D", "zFogRadial", 1);
        final float bright = readIniFloat("VIDEO", "zVidBrightness", 0.5f);
        final float gamma  = readIniFloat("VIDEO", "zVidGamma", 0.5f);
        final String[] rainNames = {"Выкл", "Слабый", "Обычный", "Сильный"};
        final String[] wetNames  = {"Выкл", "Тёмная", "С отражениями"};
        final String[] items = {
            "Безопасный режим: " + (safe ? "ВКЛ" : "Выкл"),
            "3D-разрешение: " + res + "%",
            "Прорисовка мира: " + sightLabel(sight),
            "Прорисовка объектов: " + vobDistLabel(vobD),
            "Качество текстур: " + texLabel(texQ),
            "Тени: " + shadowLabel(sh),
            "Лимит FPS: " + fps,
            "SSAO эффекты: " + (ssao != 0 ? "Вкл" : "Выкл"),
            "Отражения воды: " + (refl != 0 ? "Вкл" : "Выкл"),
            "Отражения окружения: " + (envMap != 0 ? "Вкл" : "Выкл"),
            "Тени облаков: " + (cloudSh != 0 ? "Вкл" : "Выкл"),
            "Ветер и листва: " + (wind != 0 ? "Вкл" : "Выкл"),
            "Лучи солнца: " + (sunRays != 0 ? "Вкл" : "Выкл"),
            "Дождь: " + rainNames[Math.max(0, Math.min(3, rain))],
            "Мокрая земля: " + wetNames[Math.max(0, Math.min(2, wet))],
            "Яркость: " + Math.round(bright * 100f) + "%",
            "Гамма: " + Math.round(gamma * 100f) + "%"
        };
        themedDialog("Графика и мир")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        applySafeMode(!safe);
                    } else {
                        if (safe && which < 15) {
                            writeIniInt("MOBILE", "version", 12);
                            writeIniInt("MOBILE", "safemode", 0);
                        }
                        if (which == 1) writeIniInt("MOBILE", "resolution", res == 25 ? 50 : res == 50 ? 75 : res == 75 ? 100 : 25);
                        else if (which == 2) writeIniInt("PERFORMANCE", "sightValue", nextSight(sight));
                        else if (which == 3) writeIniStr("ENGINE", "zVobFarClipZScale", nextVobDist(vobD));
                        else if (which == 4) writeIniStr("INTERNAL", "texDetailIndex", nextTex(texQ));
                        else if (which == 5) writeIniInt("MOBILE", "shadows", nextShadow(sh));
                        else if (which == 6) writeIniInt("MOBILE", "fps", fps == 30 ? 45 : fps == 45 ? 60 : 30);
                        else if (which == 7) writeIniInt("MOBILE", "effects", ssao != 0 ? 0 : 1);
                        else if (which == 8) writeIniInt("MOBILE", "reflections", refl != 0 ? 0 : 1);
                        else if (which == 9) writeIniInt("ENGINE", "zEnvMappingEnabled", envMap != 0 ? 0 : 1);
                        else if (which == 10) writeIniInt("ENGINE", "zCloudShadowScale", cloudSh != 0 ? 0 : 1);
                        else if (which == 11) writeIniInt("ENGINE", "zWindEnabled", wind != 0 ? 0 : 1);
                        else if (which == 12) writeIniInt("RENDERER_D3D", "zFogRadial", sunRays != 0 ? 0 : 1);
                        else if (which == 13) writeIniInt("MOBILE", "rain", (rain + 1) % 4);
                        else if (which == 14) writeIniInt("MOBILE", "wetground", (wet + 1) % 3);
                        else if (which == 15) writeIniStr("VIDEO", "zVidBrightness", nextTone(bright));
                        else if (which == 16) writeIniStr("VIDEO", "zVidGamma", nextTone(gamma));
                    }
                    showGraphicsSettings();
                })
                .setNegativeButton("Назад", (d, w) -> showSettingsDialog())
                .show();
    }

    private void showControlsSettings() {
        final int subNpc  = readIniInt("GAME", "subTitles", 1);
        final int subHero = readIniInt("GAME", "subTitlesPlayer", 1);
        final int rawBtn  = readIniInt("MOBILE", "buttons", 120);
        final int btn     = (rawBtn >= 60 && rawBtn <= 140) ? rawBtn : 120;
        final int rawOpa  = readIniInt("MOBILE", "opacity", 100);
        final int opa     = (rawOpa >= 20 && rawOpa <= 100) ? rawOpa : 100;
        final int rawSens = readIniInt("MOBILE", "sensitivity", 100);
        final int sens    = (rawSens >= 60 && rawSens <= 180) ? rawSens : 100;
        final int vib     = readIniInt("MOBILE", "vibration", 1);
        final int rawGui  = readIniInt("MOBILE", "gui", 100);
        final int gui     = (rawGui >= 60 && rawGui <= 160) ? rawGui : 100;
        final int rawDlg  = readIniInt("MOBILE", "dialogsize", 90);
        final int dlg     = (rawDlg >= 50 && rawDlg <= 150) ? rawDlg : 90;
        final int strf    = readIniInt("MOBILE", "strafe", 1);
        final int lock    = readIniInt("MOBILE", "autolock", 0);
        final int rawCsz  = readIniInt("MOBILE", "chatsize", 100);
        final int csz     = (rawCsz >= 70 && rawCsz <= 150) ? rawCsz : 100;
        final String[] items = {
            "Субтитры диалогов NPC: " + (subNpc != 0 ? "Вкл" : "Выкл"),
            "Субтитры реплик героя: " + (subHero != 0 ? "Вкл" : "Выкл"),
            "Размер шрифта чата: " + csz + "%",
            "Размер кнопок: " + btn + "%",
            "Прозрачность кнопок: " + opa + "%",
            "Чувствительность камеры: " + sens + "%",
            "Вибрация: " + (vib != 0 ? "Вкл" : "Выкл"),
            "Масштаб интерфейса: " + gui + "%",
            "Размер диалогов: " + dlg + "%",
            "Кнопки стрейфа: " + (strf != 0 ? "Вкл" : "Выкл"),
            "Автоприцел: " + (lock != 0 ? "Вкл" : "Выкл")
        };
        themedDialog("Игра, субтитры и управление")
                .setItems(items, (d, which) -> {
                    if (which == 0) writeIniInt("GAME", "subTitles", subNpc != 0 ? 0 : 1);
                    else if (which == 1) writeIniInt("GAME", "subTitlesPlayer", subHero != 0 ? 0 : 1);
                    else if (which == 2) writeIniInt("MOBILE", "chatsize", csz >= 150 ? 70 : csz + 10);
                    else if (which == 3) writeIniInt("MOBILE", "buttons", btn < 80 ? 80 : btn < 100 ? 100 : btn < 120 ? 120 : btn < 140 ? 140 : 60);
                    else if (which == 4) writeIniInt("MOBILE", "opacity", opa < 50 ? 50 : opa < 75 ? 75 : opa < 100 ? 100 : 30);
                    else if (which == 5) writeIniInt("MOBILE", "sensitivity", sens >= 180 ? 60 : sens + 20);
                    else if (which == 6) writeIniInt("MOBILE", "vibration", vib != 0 ? 0 : 1);
                    else if (which == 7) writeIniInt("MOBILE", "gui", gui >= 160 ? 60 : gui + 20);
                    else if (which == 8) writeIniInt("MOBILE", "dialogsize", dlg < 90 ? 90 : dlg < 110 ? 110 : dlg < 130 ? 130 : 70);
                    else if (which == 9) writeIniInt("MOBILE", "strafe", strf != 0 ? 0 : 1);
                    else if (which == 10) writeIniInt("MOBILE", "autolock", lock != 0 ? 0 : 1);
                    showControlsSettings();
                })
                .setNegativeButton("Назад", (d, w) -> showSettingsDialog())
                .show();
    }

    private void showAudioSettings() {
        final int sfxOn  = readIniInt("SOUND", "soundEnabled", 1);
        final int musOn  = readIniInt("SOUND", "musicEnabled", 1);
        final int sfxPct = Math.round(Math.max(0f, Math.min(1f, readIniFloat("SOUND", "soundVolume", 0.5f))) * 100f);
        final int musPct = Math.round(Math.max(0f, Math.min(1f, readIniFloat("SOUND", "musicVolume", 0.5f))) * 100f);
        final String[] items = {
            "Звуки игры: " + (sfxOn != 0 ? "Вкл" : "Выкл"),
            "Громкость звуков: " + sfxPct + "%",
            "Музыка: " + (musOn != 0 ? "Вкл" : "Выкл"),
            "Громкость музыки: " + musPct + "%"
        };
        themedDialog("Звук и музыка")
                .setItems(items, (d, which) -> {
                    if (which == 0) writeIniInt("SOUND", "soundEnabled", sfxOn != 0 ? 0 : 1);
                    else if (which == 1) {
                        int next = sfxPct >= 100 ? 0 : Math.min(100, ((sfxPct / 10) + 1) * 10);
                        writeIniStr("SOUND", "soundVolume", String.format(java.util.Locale.US, "%.2f", next / 100f));
                    } else if (which == 2) writeIniInt("SOUND", "musicEnabled", musOn != 0 ? 0 : 1);
                    else if (which == 3) {
                        int next = musPct >= 100 ? 0 : Math.min(100, ((musPct / 10) + 1) * 10);
                        writeIniStr("SOUND", "musicVolume", String.format(java.util.Locale.US, "%.2f", next / 100f));
                    }
                    showAudioSettings();
                })
                .setNegativeButton("Назад", (d, w) -> showSettingsDialog())
                .show();
    }

    private void showDevSettings() {
        final String[] items = {
            "Адрес сервера (" + prefs.getString("rather_server", DEFAULT_SERVER) + ")",
            "Моды (обновить coop.zip)"
        };
        themedDialog("Для разработчиков")
                .setItems(items, (d, which) -> {
                    if (which == 0) showServerDialog();
                    else if (which == 1) startActivity(new Intent(this, ModsActivity.class));
                })
                .setNegativeButton("Назад", (d, w) -> showSettingsDialog())
                .show();
    }

    private void showServerDialog() {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setTextColor(COL_TEXT);
        input.setText(prefs.getString("rather_server", DEFAULT_SERVER));
        input.setPadding(dp(18), dp(12), dp(18), dp(12));
        themedDialog("Сервер (IP:порт)")
                .setView(input)
                .setPositiveButton("Сохранить", (d, w) -> {
                    String srv = input.getText().toString().trim();
                    if (!srv.isEmpty()) {
                        prefs.edit().putString("rather_server", srv).apply();
                        fetchServerStatusAsync();
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    // ---- Выбор папки Gothic II

    private boolean hasStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            return Environment.isExternalStorageManager();
        return checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void pickFolder() {
        if (hasStorageAccess()) {
            showFolderPicker();
            return;
        }
        waitingForFolderPermission = true;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            requestPermissions(new String[] {
                    android.Manifest.permission.READ_EXTERNAL_STORAGE,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, REQUEST_STORAGE);
            return;
        }
        themedDialog("Доступ к файлам")
                .setMessage("Чтобы открыть папку Gothic II на телефоне, разреши доступ ко всем файлам на следующем экране и вернись обратно.")
                .setPositiveButton("Разрешить", (d, w) -> openAllFilesSettings())
                .setNegativeButton("Отмена", (d, w) -> waitingForFolderPermission = false)
                .setOnCancelListener(d -> waitingForFolderPermission = false)
                .show();
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.R)
    private void openAllFilesSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
        } catch (android.content.ActivityNotFoundException e) {
            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == REQUEST_STORAGE) {
            WorkDir.prepare(this);
            if (waitingForFolderPermission) {
                waitingForFolderPermission = false;
                if (hasStorageAccess()) showFolderPicker();
                else Toast.makeText(this, "Без доступа к файлам папку выбрать нельзя.", Toast.LENGTH_LONG).show();
            }
        }
    }

    private static boolean hasVisibleSubdirs(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        File[] children = dir.listFiles();
        if (children == null) return false;
        for (File f : children) {
            if (f != null && f.isDirectory() && !f.isHidden()) return true;
        }
        return false;
    }

    private void showFolderPicker() {
        final File envRoot = Environment.getExternalStorageDirectory();
        final File primaryRoot = new File("/storage/emulated/0");
        final boolean isClonedEnv = envRoot != null
                && envRoot.getAbsolutePath().contains("/emulated/")
                && !envRoot.getAbsolutePath().endsWith("/emulated/0");
        File startDir = envRoot != null ? envRoot : primaryRoot;
        if ((isClonedEnv || !hasVisibleSubdirs(startDir)) && hasVisibleSubdirs(primaryRoot)) {
            startDir = primaryRoot;
        }

        final File[] current = {startDir};
        final File[] parent = {null};
        final List<File> entries = new ArrayList<>();

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(18), dp(8), dp(18), 0);

        final TextView path = new TextView(this);
        path.setTextSize(12.5f);
        path.setTextColor(COL_MUTED);
        path.setPadding(0, 0, 0, dp(6));
        layout.addView(path);

        final TextView cloneHint = new TextView(this);
        cloneHint.setTextSize(11.5f);
        cloneHint.setTextColor(COL_WARN);
        cloneHint.setPadding(0, 0, 0, dp(8));
        cloneHint.setVisibility(View.GONE);
        layout.addView(cloneHint);

        LinearLayout quickBar = new LinearLayout(this);
        quickBar.setOrientation(LinearLayout.HORIZONTAL);
        quickBar.setPadding(0, 0, 0, dp(6));
        Button btnZero = new Button(this);
        btnZero.setText("Память (/0)");
        btnZero.setTextSize(11f);
        Button btnEnv = new Button(this);
        btnEnv.setText("Текущая");
        btnEnv.setTextSize(11f);
        Button btnManual = new Button(this);
        btnManual.setText("Ввести путь");
        btnManual.setTextSize(11f);
        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        quickBar.addView(btnZero, qLp);
        quickBar.addView(btnEnv, qLp);
        quickBar.addView(btnManual, qLp);
        layout.addView(quickBar);

        final ListView list = new ListView(this);
        layout.addView(list, new LinearLayout.LayoutParams(-1, dp(200)));

        final ArrayAdapter<File> adapter = new ArrayAdapter<File>(this, android.R.layout.simple_list_item_1, entries) {
            @Override
            public View getView(int position, View convert, ViewGroup group) {
                TextView view = (TextView) super.getView(position, convert, group);
                File f = getItem(position);
                view.setTextColor(COL_TEXT);
                if (f != null) {
                    view.setText(f == parent[0] ? ".." : (isInstallation(f) ? "✓  " : "") + f.getName());
                }
                return view;
            }
        };
        list.setAdapter(adapter);

        final Runnable show = () -> {
            File dir = current[0];
            path.setText(dir.getAbsolutePath() + (isInstallation(dir) ? "   ✓" : ""));
            entries.clear();
            parent[0] = dir.getParentFile();
            if (parent[0] != null) entries.add(parent[0]);
            File[] children = dir.listFiles();
            int dirCount = 0;
            if (children != null) {
                Arrays.sort(children, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                for (File f : children) {
                    if (f.isDirectory() && !f.isHidden()) {
                        entries.add(f);
                        dirCount++;
                    }
                }
            }
            if (dirCount == 0 && !isInstallation(dir)) {
                if (isClonedEnv || dir.getAbsolutePath().contains("/emulated/999")) {
                    cloneHint.setText("Клон-профиль Android (emulated/999) изолирует память от /emulated/0. Нажми «Память (/0)», «Ввести путь» или скопируй папку Gothic2 в память клона.");
                } else {
                    cloneHint.setText("В этой папке нет доступных подпапок. Проверь разрешение «Доступ ко всем файлам» или нажми «Ввести путь».");
                }
                cloneHint.setVisibility(View.VISIBLE);
            } else {
                cloneHint.setVisibility(View.GONE);
            }
            adapter.notifyDataSetChanged();
            list.setSelection(0);
        };

        btnZero.setOnClickListener(v -> {
            current[0] = primaryRoot;
            show.run();
        });
        btnEnv.setOnClickListener(v -> {
            current[0] = envRoot != null ? envRoot : primaryRoot;
            show.run();
        });
        btnManual.setOnClickListener(v -> {
            final EditText input = new EditText(this);
            input.setSingleLine(true);
            input.setTextColor(COL_TEXT);
            input.setText(current[0].getAbsolutePath());
            input.setPadding(dp(18), dp(12), dp(18), dp(12));
            themedDialog("Путь к папке Gothic II")
                    .setView(input)
                    .setPositiveButton("Перейти", (d, w) -> {
                        String raw = input.getText().toString().trim();
                        if (!raw.isEmpty()) {
                            File target = new File(raw);
                            if (target.exists() && target.isDirectory()) {
                                current[0] = target;
                                show.run();
                            } else {
                                Toast.makeText(this, "Папка не найдена или недоступна из клон-профиля.", Toast.LENGTH_LONG).show();
                            }
                        }
                    })
                    .setNegativeButton("Отмена", null)
                    .show();
        });

        list.setOnItemClickListener((p, v, position, id) -> {
            current[0] = entries.get(position);
            show.run();
        });

        final AlertDialog dialog = themedDialog("Выбор папки Gothic II")
                .setView(layout)
                .setPositiveButton("Выбрать эту папку", null)
                .setNegativeButton("Отмена", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            File resolved = resolveInstallationDir(current[0]);
            if (resolved == null) {
                Toast.makeText(this, "Это не папка Gothic II: нужны папки Data, _work и System.", Toast.LENGTH_LONG).show();
                return;
            }
            if (!resolved.equals(current[0])) {
                Toast.makeText(this, "Найдена папка Gothic II внутри: " + resolved.getName(), Toast.LENGTH_SHORT).show();
            }
            GameRoots.link(this, GAME_FOLDER, resolved);
            ensureFirstRunIni();
            dialog.dismiss();
            refreshStatus();
            pushSettingsToWeb();
        });
        show.run();
    }

    // ---- Драйвер GPU (Turnip / Adreno)

    private void showGpuDriver() {
        if (!GpuDriver.supported()) {
            themedDialog("Драйвер GPU")
                    .setMessage("Кастомные драйверы (Turnip) поддерживаются только на Snapdragon (Adreno) и Android 9+. Сейчас используется стандартный драйвер устройства.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        final List<GpuDriver.Driver> list = GpuDriver.list(this);
        final GpuDriver.Driver sel = GpuDriver.selected(this);
        final String[] names = new String[list.size() + 1];
        names[0] = "Драйвер телефона (по умолчанию)";
        int checked = 0;
        for (int i = 0; i < list.size(); ++i) {
            names[i + 1] = list.get(i).title();
            if (sel != null && sel.id.equals(list.get(i).id)) checked = i + 1;
        }
        final int[] choice = {checked};

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(6), dp(20), dp(6));

        RadioGroup radios = new RadioGroup(this);
        for (int k = 0; k < names.length; ++k) {
            RadioButton r = new RadioButton(this);
            r.setId(View.generateViewId());
            r.setText(names[k]);
            r.setTextColor(COL_TEXT);
            radios.addView(r);
            final int index = k;
            r.setOnCheckedChangeListener((v, on) -> { if (on) choice[0] = index; });
            if (k == checked) r.setChecked(true);
        }
        body.addView(radios);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);

        AlertDialog.Builder b = themedDialog("Драйвер GPU")
                .setView(scroll)
                .setPositiveButton("OK", (d, w) -> {
                    GpuDriver.select(this, choice[0] == 0 ? null : list.get(choice[0] - 1));
                    pushSettingsToWeb();
                    Toast.makeText(this, "Применится при следующем запуске.", Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("Добавить (.zip)", (d, w) -> {
                    Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    open.addCategory(Intent.CATEGORY_OPENABLE);
                    open.setType("*/*");
                    try {
                        startActivityForResult(open, REQUEST_GPU_DRIVER);
                    } catch (RuntimeException e) {
                        Toast.makeText(this, String.valueOf(e.getMessage()), Toast.LENGTH_LONG).show();
                    }
                });
        if (!list.isEmpty()) {
            b.setNegativeButton("Удалить", (d, w) -> {
                if (choice[0] == 0) return;
                GpuDriver.remove(this, list.get(choice[0] - 1));
                showGpuDriver();
            });
        }
        b.show();
    }

    private void installGpuDriver(Uri uri) {
        Toast.makeText(this, "Установка драйвера...", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                final GpuDriver.Driver d = GpuDriver.install(this, uri);
                GpuDriver.select(this, d);
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    Toast.makeText(this, "Драйвер " + d.title() + " установлен.", Toast.LENGTH_LONG).show();
                    showGpuDriver();
                });
            } catch (IOException | RuntimeException e) {
                final String why = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    themedDialog("Ошибка установки драйвера").setMessage(why).setPositiveButton("OK", null).show();
                });
            }
        }, "gpu-driver").start();
    }

    private void gpuDriverCrashed() {
        final GpuDriver.Driver d = GpuDriver.crashed(this);
        if (d == null || isFinishing()) return;
        themedDialog("Драйвер GPU")
                .setMessage("Игра закрылась с драйвером " + d.title() + ". Включён стандартный драйвер телефона.")
                .setPositiveButton("OK", null)
                .show();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQUEST_GPU_DRIVER && result == RESULT_OK && data != null && data.getData() != null) {
            installGpuDriver(data.getData());
        }
    }

    private void checkGameExit() {
        long started = prefs.getLong("started", 0);
        if (started == 0 || askedAboutExit) return;
        prefs.edit().remove("started").apply();
        boolean quick = System.currentTimeMillis() - started < 25000;
        if (!quick && !Logs.crashedSince(this, started)) return;
        askedAboutExit = true;
        String tail = Logs.tail(new File(WorkDir.current(this), "crash.log"), 1500);
        if (tail.isEmpty()) tail = Logs.tail(new File(WorkDir.current(this), "log.txt"), 1500);
        if (isActivityDead()) return;
        AlertDialog.Builder cb = themedDialog("Игра закрылась")
                .setMessage("Игра завершилась сразу после запуска.\n\n" + tail)
                .setPositiveButton("Поделиться логом", (d, w) -> {
                    askedAboutExit = false;
                    Logs.share(this);
                })
                .setNegativeButton("Закрыть", (d, w) -> askedAboutExit = false)
                .setOnCancelListener(d -> askedAboutExit = false);
        if (!isSafeModeEnabled()) {
            cb.setNeutralButton("Безопасный режим", (d, w) -> {
                askedAboutExit = false;
                applySafeMode(true);
                Toast.makeText(this, "Безопасный режим включён. Попробуй запустить игру снова.", Toast.LENGTH_LONG).show();
            });
        }
        cb.show();
    }
}
