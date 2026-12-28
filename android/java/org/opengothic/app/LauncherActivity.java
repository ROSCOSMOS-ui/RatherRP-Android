package org.opengothic.app;

import android.app.Activity;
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
    private WebView webView;
    private volatile String currentNick = "Player";
    private volatile boolean serverOnline = false;
    private volatile int serverPlayers = 0;
    private volatile int serverMaxPlayers = 100;
    private volatile String serverVersion = "";
    private volatile boolean serverMaintenance = false;
    private volatile String serverUpdateMessage = "";
    private volatile boolean statusFetchInFlight = false;
    private MediaPlayer bgmPlayer;
    private boolean bgmMuted = false;
    private long lastPlayClickMs = 0L;
    private boolean waitingForFolderPermission;
    private boolean askedAboutExit;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        external = getExternalFilesDir(null);
        if (external == null) {
            finish();
            return;
        }
        prefs = getSharedPreferences(SteamBridge.PREFS, MODE_PRIVATE);
        String saved = sanitizeNick(prefs.getString("rather_nick", ""));
        currentNick = saved.isEmpty() ? "Player" : saved;
        bgmMuted = prefs.getBoolean("rather_bgm_muted", false);
        SystemUi.hideBars(this);
        setContentView(buildUi());
        WorkDir.prepare(this);
        refreshStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        SystemUi.hideBars(this);
        gpuDriverCrashed();
        if (external == null) return;
        WorkDir.prepare(this);
        refreshStatus();
        fetchServerStatusAsync();
        startBgmIfAllowed();
        if (waitingForFolderPermission && hasStorageAccess()) {
            waitingForFolderPermission = false;
            showFolderPicker();
        }
        checkGameExit();
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveCurrentNick();
        pauseBgm();
    }

    @Override
    protected void onDestroy() {
        releaseBgm();
        if (webView != null) {
            try { webView.destroy(); } catch (Throwable ignored) {}
            webView = null;
        }
        super.onDestroy();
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
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(COL_BG);

        webView = new WebView(this);
        webView.setBackgroundColor(COL_BG);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowFileAccessFromFileURLs(true);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);
        ws.setTextZoom(100);

        webView.addJavascriptInterface(new LauncherJsBridge(), "RatherLauncher");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                pushInitToWeb();
                fetchServerStatusAsync();
            }
        });
        webView.loadUrl("file:///android_asset/launcher/index.html");

        root.addView(webView, new FrameLayout.LayoutParams(-1, -1));
        return root;
    }

    private String buildInitJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("clientVersion", APP_VERSION);
            o.put("nick", currentNick);
            o.put("folderReady", isInstallation(gameRoot()));
            o.put("bgmMuted", bgmMuted);
            return o.toString();
        } catch (Throwable ignored) {
            return "{}";
        }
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
        final WebView wv = webView;
        if (wv == null) return;
        final String js = "window.RatherUI && window.RatherUI.applyInit(" + JSONObject.quote(buildInitJson()) + ");";
        runOnUiThread(() -> {
            if (webView != null) webView.evaluateJavascript(js, null);
        });
    }

    private void pushServerStatusToWeb() {
        final WebView wv = webView;
        if (wv == null) return;
        final String js = "window.RatherUI && window.RatherUI.applyServerStatus(" + JSONObject.quote(buildServerStatusJson()) + ");";
        runOnUiThread(() -> {
            if (webView != null) webView.evaluateJavascript(js, null);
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

        @JavascriptInterface
        public boolean toggleMusic() {
            bgmMuted = !bgmMuted;
            if (prefs != null) {
                prefs.edit().putBoolean("rather_bgm_muted", bgmMuted).apply();
            }
            runOnUiThread(() -> {
                if (bgmMuted) pauseBgm();
                else startBgmIfAllowed();
            });
            return bgmMuted;
        }
    }

    private void startBgmIfAllowed() {
        if (bgmMuted) return;
        try {
            if (bgmPlayer != null) {
                if (!bgmPlayer.isPlaying()) {
                    bgmPlayer.start();
                }
                return;
            }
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
            mp.setVolume(0.32f, 0.32f);
            mp.setOnPreparedListener(player -> {
                if (!bgmMuted && !isFinishing()) {
                    try { player.start(); } catch (Throwable ignored) {}
                }
            });
            mp.prepareAsync();
            bgmPlayer = mp;
        } catch (Throwable ignored) {
            releaseBgm();
        }
    }

    private void pauseBgm() {
        if (bgmPlayer != null) {
            try {
                if (bgmPlayer.isPlaying()) bgmPlayer.pause();
            } catch (Throwable ignored) {}
        }
    }

    private void releaseBgm() {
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

        File workDir = WorkDir.forGame(this, GAME_FOLDER, rootDir);
        writeRatherConfig(workDir, nick, srv);
        // На случай если движок читает WorkDir.current(this)
        File curWorkDir = WorkDir.current(this);
        if (curWorkDir != null && !curWorkDir.equals(workDir)) {
            writeRatherConfig(curWorkDir, nick, srv);
        }

        Texts.writeGameLanguage(new File(external, GAME_FOLDER), Texts.steamLanguage(), false);
        String path = GameRoots.gameTxt(this, GAME_FOLDER);
        try {
            GameRoots.writeGameTxt(external, path, "-", workDir);
        } catch (IOException ignored) {}

        File activeIni = iniFile();
        try {
            File launchJson = new File(getFilesDir(), "rather_launch.json");
            String payload = "{\"nick\":\"" + jsonEsc(nick) + "\",\"server\":\"" + jsonEsc(srv)
                    + "\",\"ini\":\"" + jsonEsc(activeIni.getAbsolutePath()) + "\"}\n";
            try (FileOutputStream out = new FileOutputStream(launchJson)) {
                out.write(payload.getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {}

        Intent gameIntent = new Intent(this, GameActivity.class);
        gameIntent.putExtra("rather_nick", nick);
        gameIntent.putExtra("rather_server", srv);
        gameIntent.putExtra("rather_ini_path", activeIni.getAbsolutePath());
        pauseBgm();
        startActivity(gameIntent);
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

    private int readIniInt(String section, String key, int def) {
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
                        try { return Integer.parseInt(t.substring(eq + 1).trim()); } catch (NumberFormatException ignored) {}
                    }
                }
            }
        } catch (IOException ignored) {}
        return def;
    }

    private void writeIniInt(String section, String key, int val) {
        writeIniIntToFile(iniFile(), section, key, val);
        File cur = WorkDir.current(this);
        File primary = iniFile().getParentFile();
        if (cur != null && primary != null && !cur.equals(primary)) {
            File altIni = new File(cur, "Gothic.ini");
            writeIniIntToFile(altIni, section, key, val);
        }
    }

    private void writeIniIntToFile(File f, String section, String key, int val) {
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

    private AlertDialog.Builder themedDialog(String title) {
        return new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title);
    }

    private void showSettingsDialog() {
        final String[] items = {
            "Графика",
            "Управление и интерфейс",
            "Папка Gothic II",
            "Драйвер GPU",
            "Для разработчиков (Тест)"
        };
        themedDialog("Настройки Rather")
                .setItems(items, (d, which) -> {
                    if (which == 0) showGraphicsSettings();
                    else if (which == 1) showControlsSettings();
                    else if (which == 2) pickFolder();
                    else if (which == 3) showGpuDriver();
                    else if (which == 4) showDevSettings();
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

    private void showGraphicsSettings() {
        final int rawRes = readIniInt("MOBILE", "resolution", 50);
        final int res  = (rawRes == 25 || rawRes == 50 || rawRes == 75 || rawRes == 100) ? rawRes : 50;
        final int sh   = sanitizeShadow(readIniInt("MOBILE", "shadows", 256));
        final int ssao = readIniInt("MOBILE", "effects", 0);
        final int rawFps = readIniInt("MOBILE", "fps", 30);
        final int fps  = (rawFps == 30 || rawFps == 45 || rawFps == 60) ? rawFps : 30;
        final int refl = readIniInt("MOBILE", "reflections", 1);
        final int rain = readIniInt("MOBILE", "rain", 2);
        final int wet  = readIniInt("MOBILE", "wetground", 2);
        final String[] rainNames = {"Выкл", "Слабый", "Обычный", "Сильный"};
        final String[] wetNames  = {"Выкл", "Тёмная", "С отражениями"};
        final String[] items = {
            "3D-разрешение: " + res + "%",
            "Тени: " + shadowLabel(sh),
            "SSAO эффекты: " + (ssao != 0 ? "Вкл" : "Выкл"),
            "Лимит FPS: " + fps,
            "Отражения воды: " + (refl != 0 ? "Вкл" : "Выкл"),
            "Дождь: " + rainNames[Math.max(0, Math.min(3, rain))],
            "Мокрая земля: " + wetNames[Math.max(0, Math.min(2, wet))]
        };
        themedDialog("Настройки графики")
                .setItems(items, (d, which) -> {
                    if (which == 0) writeIniInt("MOBILE", "resolution", res == 25 ? 50 : res == 50 ? 75 : res == 75 ? 100 : 25);
                    else if (which == 1) writeIniInt("MOBILE", "shadows", nextShadow(sh));
                    else if (which == 2) writeIniInt("MOBILE", "effects", ssao != 0 ? 0 : 1);
                    else if (which == 3) writeIniInt("MOBILE", "fps", fps == 30 ? 45 : fps == 45 ? 60 : 30);
                    else if (which == 4) writeIniInt("MOBILE", "reflections", refl != 0 ? 0 : 1);
                    else if (which == 5) writeIniInt("MOBILE", "rain", (rain + 1) % 4);
                    else if (which == 6) writeIniInt("MOBILE", "wetground", (wet + 1) % 3);
                    showGraphicsSettings();
                })
                .setNegativeButton("Назад", (d, w) -> showSettingsDialog())
                .show();
    }

    private void showControlsSettings() {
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
            "Размер кнопок: " + btn + "%",
            "Прозрачность кнопок: " + opa + "%",
            "Чувствительность камеры: " + sens + "%",
            "Вибрация: " + (vib != 0 ? "Вкл" : "Выкл"),
            "Масштаб интерфейса: " + gui + "%",
            "Размер диалогов: " + dlg + "%",
            "Кнопки стрейфа: " + (strf != 0 ? "Вкл" : "Выкл"),
            "Автоприцел: " + (lock != 0 ? "Вкл" : "Выкл"),
            "Размер шрифта чата: " + csz + "%"
        };
        themedDialog("Управление и интерфейс")
                .setItems(items, (d, which) -> {
                    if (which == 0) writeIniInt("MOBILE", "buttons", btn < 80 ? 80 : btn < 100 ? 100 : btn < 120 ? 120 : btn < 140 ? 140 : 60);
                    else if (which == 1) writeIniInt("MOBILE", "opacity", opa < 50 ? 50 : opa < 75 ? 75 : opa < 100 ? 100 : 30);
                    else if (which == 2) writeIniInt("MOBILE", "sensitivity", sens >= 180 ? 60 : sens + 20);
                    else if (which == 3) writeIniInt("MOBILE", "vibration", vib != 0 ? 0 : 1);
                    else if (which == 4) writeIniInt("MOBILE", "gui", gui >= 160 ? 60 : gui + 20);
                    else if (which == 5) writeIniInt("MOBILE", "dialogsize", dlg < 90 ? 90 : dlg < 110 ? 110 : dlg < 130 ? 130 : 70);
                    else if (which == 6) writeIniInt("MOBILE", "strafe", strf != 0 ? 0 : 1);
                    else if (which == 7) writeIniInt("MOBILE", "autolock", lock != 0 ? 0 : 1);
                    else if (which == 8) writeIniInt("MOBILE", "chatsize", csz >= 150 ? 70 : csz + 10);
                    showControlsSettings();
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

    private void showFolderPicker() {
        final File[] current = {Environment.getExternalStorageDirectory()};
        final File[] parent = {null};
        final List<File> entries = new ArrayList<>();

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(18), dp(8), dp(18), 0);

        final TextView path = new TextView(this);
        path.setTextSize(12.5f);
        path.setTextColor(COL_MUTED);
        path.setPadding(0, 0, 0, dp(8));
        layout.addView(path);

        final ListView list = new ListView(this);
        layout.addView(list, new LinearLayout.LayoutParams(-1, dp(210)));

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
            if (children != null) {
                Arrays.sort(children, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                for (File f : children) {
                    if (f.isDirectory() && !f.isHidden()) entries.add(f);
                }
            }
            adapter.notifyDataSetChanged();
            list.setSelection(0);
        };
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
            if (!isInstallation(current[0])) {
                Toast.makeText(this, "Это не папка Gothic II: нужны папки Data, _work и System.", Toast.LENGTH_LONG).show();
                return;
            }
            GameRoots.link(this, GAME_FOLDER, current[0]);
            dialog.dismiss();
            refreshStatus();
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
        themedDialog("Игра закрылась")
                .setMessage("Игра завершилась сразу после запуска.\n\n" + tail)
                .setPositiveButton("Поделиться логом", (d, w) -> {
                    askedAboutExit = false;
                    Logs.share(this);
                })
                .setNegativeButton("Закрыть", (d, w) -> askedAboutExit = false)
                .setOnCancelListener(d -> askedAboutExit = false)
                .show();
    }
}
