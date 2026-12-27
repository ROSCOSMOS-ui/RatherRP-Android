package org.opengothic.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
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
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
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

    // Приглушённая средневековая палитра Rather RP (slate / sage / steel)
    private static final int COL_BG        = 0xff0b1013;
    private static final int COL_TEXT      = 0xffeaf1ee;
    private static final int COL_MUTED     = 0xff9ab0ad;
    private static final int COL_ACCENT    = 0xff82ae9e;
    private static final int COL_WARN      = 0xffd1867e;
    private static final int COL_CARD_TOP  = 0xe011181d;
    private static final int COL_CARD_BOT  = 0xeb0b1014;
    private static final int COL_CARD_STR  = 0xbb567572;

    private SharedPreferences prefs;
    private File external;
    private EditText nickInput;
    private TextView folderStatusDot;
    private TextView folderStatusText;
    private Button pickFolderBtn;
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
    }

    private void saveCurrentNick() {
        if (nickInput == null || prefs == null) return;
        String nick = sanitizeNick(nickInput.getText().toString());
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

    private GradientDrawable cardBg(int topCol, int botCol, int strokeCol, int strokeDp, int radDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {topCol, botCol});
        g.setStroke(dp(strokeDp), strokeCol);
        g.setCornerRadius(dp(radDp));
        return g;
    }

    private RippleDrawable btnBg(int topCol, int botCol, int strokeCol, int radDp) {
        GradientDrawable g = cardBg(topCol, botCol, strokeCol, 1, radDp);
        return new RippleDrawable(ColorStateList.valueOf(0x40b8ddd2), g, null);
    }

    private void attachPressAnim(View v) {
        v.setOnTouchListener((view, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(0.965f).scaleY(0.965f).setDuration(80).start();
            } else if (ev.getAction() == MotionEvent.ACTION_UP || ev.getAction() == MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setDuration(135).start();
            }
            return false;
        });
    }

    private Bitmap loadBackgroundBitmap() {
        String[] candidates = {"rather_bg.jpg", "launcher-assets/rather_bg.jpg"};
        for (String path : candidates) {
            try (InputStream in = getAssets().open(path)) {
                Bitmap b = BitmapFactory.decodeStream(in);
                if (b != null) return b;
            } catch (IOException ignored) {}
        }
        return null;
    }

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(COL_BG);

        // 1. Полноэкранный фон (104323.jpg) с аккуратным center-crop
        final ImageView bg = new ImageView(this);
        bg.setScaleType(ImageView.ScaleType.MATRIX);
        final Bitmap bgBmp = loadBackgroundBitmap();
        if (bgBmp != null) {
            bg.setImageBitmap(bgBmp);
            bg.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or_, ob) -> {
                int vw = r - l, vh = b - t;
                if (vw <= 0 || vh <= 0) return;
                float bw = bgBmp.getWidth(), bh = bgBmp.getHeight();
                float scale = Math.max(vw / bw, vh / bh);
                float dx = (vw - bw * scale) * 0.5f;
                float dy = (vh - bh * scale) * 0.42f;
                Matrix mat = new Matrix();
                mat.setScale(scale, scale);
                mat.postTranslate(dx, dy);
                bg.setImageMatrix(mat);
            });
        }
        root.addView(bg, new FrameLayout.LayoutParams(-1, -1));

        // 2. Атмосферная виньетка (левая сторона дышит, правая и нижняя подсвечивают UI)
        View shade = new View(this);
        shade.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[] {0x42090e11, 0x260b1216, 0xaa090e12}));
        root.addView(shade, new FrameLayout.LayoutParams(-1, -1));

        View bottomShade = new View(this);
        bottomShade.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0x22080d10, 0x00080d10, 0x88070b0e}));
        root.addView(bottomShade, new FrameLayout.LayoutParams(-1, -1));

        // 3. Верхний левый бейдж бренда RATHER
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        brand.setPadding(dp(16), dp(10), dp(18), dp(10));
        brand.setBackground(cardBg(0x990e1519, 0xb3090e12, 0x66567572, 1, 14));
        brand.setElevation(dp(4));

        TextView brandTitle = new TextView(this);
        brandTitle.setText("RATHER");
        brandTitle.setTextSize(22);
        brandTitle.setLetterSpacing(0.18f);
        brandTitle.setTypeface(loadFont(true));
        brandTitle.setTextColor(COL_TEXT);
        brand.addView(brandTitle);

        TextView brandSub = new TextView(this);
        brandSub.setText("GOTHIC II · ROLEPLAY");
        brandSub.setTextSize(10);
        brandSub.setLetterSpacing(0.22f);
        brandSub.setTextColor(COL_ACCENT);
        brand.addView(brandSub);

        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        bp.setMargins(dp(22), dp(18), 0, 0);
        root.addView(brand, bp);

        // 4. Верхняя правая кнопка «Настройки»
        Button settingsBtn = new Button(this);
        settingsBtn.setText("⚙  Настройки");
        settingsBtn.setTextSize(13.5f);
        settingsBtn.setTextColor(COL_TEXT);
        settingsBtn.setAllCaps(false);
        settingsBtn.setLetterSpacing(0.03f);
        settingsBtn.setBackground(btnBg(0xd41c282e, 0xe011191e, 0xaa5c7d7c, 14));
        settingsBtn.setPadding(dp(18), dp(9), dp(18), dp(9));
        settingsBtn.setMinHeight(0);
        settingsBtn.setMinimumHeight(0);
        settingsBtn.setElevation(dp(6));
        attachPressAnim(settingsBtn);
        settingsBtn.setOnClickListener(v -> showSettingsDialog());

        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
        sp.setMargins(0, dp(18), dp(22), 0);
        root.addView(settingsBtn, sp);

        // 5. Правая нижняя стеклянная карточка входа
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(16), dp(20), dp(16));
        card.setBackground(cardBg(COL_CARD_TOP, COL_CARD_BOT, COL_CARD_STR, 1, 18));
        card.setElevation(dp(10));

        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(dp(330), -2, Gravity.BOTTOM | Gravity.END);
        cp.setMargins(0, 0, dp(22), dp(18));
        root.addView(card, cp);

        card.setAlpha(0f);
        card.setTranslationY(dp(20));
        card.animate().alpha(1f).translationY(0f).setDuration(320).start();

        // Подпись поля никнейма
        TextView nickLabel = new TextView(this);
        nickLabel.setText("ИМЯ ПЕРСОНАЖА");
        nickLabel.setTextSize(10.5f);
        nickLabel.setLetterSpacing(0.14f);
        nickLabel.setTypeface(loadFont(true));
        nickLabel.setTextColor(COL_MUTED);
        card.addView(nickLabel);

        // Поле ввода никнейма с автосохранением
        nickInput = new EditText(this);
        nickInput.setSingleLine(true);
        nickInput.setHint("Введи свой никнейм...");
        nickInput.setTextSize(17.5f);
        nickInput.setTypeface(loadFont(false));
        nickInput.setTextColor(COL_TEXT);
        nickInput.setHintTextColor(0xff677d7b);
        nickInput.setFilters(new InputFilter[] { new InputFilter.LengthFilter(28) });
        String savedNick = prefs.getString("rather_nick", "");
        if (!savedNick.isEmpty() && !"Player".equals(savedNick)) {
            nickInput.setText(savedNick);
        } else if ("Player".equals(savedNick)) {
            nickInput.setText("Player");
        }
        nickInput.setBackground(cardBg(0xcc090e11, 0xcc070b0d, 0xaa4d6b69, 1, 12));
        nickInput.setPadding(dp(14), dp(10), dp(14), dp(10));
        nickInput.setOnFocusChangeListener((v, hasFocus) -> {
            v.setBackground(cardBg(
                    0xd90a1014, 0xd9070c0f,
                    hasFocus ? 0xff82ae9e : 0xaa4d6b69,
                    1, 12));
            if (!hasFocus) saveCurrentNick();
        });
        nickInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String clean = sanitizeNick(s.toString());
                if (!clean.isEmpty()) {
                    prefs.edit().putString("rather_nick", clean).apply();
                }
            }
        });
        LinearLayout.LayoutParams nickLp = new LinearLayout.LayoutParams(-1, -2);
        nickLp.setMargins(0, dp(6), 0, dp(10));
        card.addView(nickInput, nickLp);

        // Строка статуса папки Gothic II
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(-1, -2);
        srLp.setMargins(0, 0, 0, dp(10));
        card.addView(statusRow, srLp);

        folderStatusDot = new TextView(this);
        folderStatusDot.setText("● ");
        folderStatusDot.setTextSize(11);
        statusRow.addView(folderStatusDot);

        folderStatusText = new TextView(this);
        folderStatusText.setTextSize(12);
        folderStatusText.setTextColor(COL_MUTED);
        statusRow.addView(folderStatusText);

        // Кнопка выбора папки (показывается, если папка не указана)
        pickFolderBtn = new Button(this);
        pickFolderBtn.setText("Выбрать папку Gothic II");
        pickFolderBtn.setTextSize(13.5f);
        pickFolderBtn.setTextColor(COL_TEXT);
        pickFolderBtn.setAllCaps(false);
        pickFolderBtn.setBackground(btnBg(0xdd273b40, 0xdd18262b, 0xff5f8689, 12));
        pickFolderBtn.setPadding(dp(14), dp(9), dp(14), dp(9));
        pickFolderBtn.setMinHeight(0);
        pickFolderBtn.setMinimumHeight(0);
        attachPressAnim(pickFolderBtn);
        pickFolderBtn.setOnClickListener(v -> pickFolder());
        LinearLayout.LayoutParams pfLp = new LinearLayout.LayoutParams(-1, -2);
        pfLp.setMargins(0, 0, 0, dp(10));
        card.addView(pickFolderBtn, pfLp);

        // Главная кнопка «ИГРАТЬ»
        Button playBtn = new Button(this);
        playBtn.setText("ИГРАТЬ");
        playBtn.setTextSize(16);
        playBtn.setLetterSpacing(0.12f);
        playBtn.setTextColor(0xfff4faf7);
        playBtn.setTypeface(loadFont(true));
        playBtn.setBackground(btnBg(0xff4e7a6d, 0xff315249, 0xff8cb8aa, 13));
        playBtn.setPadding(dp(18), dp(12), dp(18), dp(12));
        playBtn.setMinHeight(0);
        playBtn.setMinimumHeight(0);
        playBtn.setElevation(dp(6));
        attachPressAnim(playBtn);
        playBtn.setOnClickListener(v -> launchGame());
        card.addView(playBtn, new LinearLayout.LayoutParams(-1, -2));

        return root;
    }

    private void refreshStatus() {
        if (folderStatusText == null || pickFolderBtn == null || external == null) return;
        boolean ok = isInstallation(gameRoot());
        if (ok) {
            folderStatusDot.setTextColor(COL_ACCENT);
            folderStatusText.setText("Gothic II готова к запуску");
            folderStatusText.setTextColor(0xffb4ccc4);
            pickFolderBtn.setVisibility(View.GONE);
        } else {
            folderStatusDot.setTextColor(COL_WARN);
            folderStatusText.setText("Папка Gothic II не выбрана");
            folderStatusText.setTextColor(COL_WARN);
            pickFolderBtn.setVisibility(View.VISIBLE);
        }
    }

    private File gameRoot() {
        return GameRoots.of(this, external, GAME_FOLDER);
    }

    private static boolean isInstallation(File dir) {
        return dir != null && GameRoots.isInstallation(dir);
    }

    private void launchGame() {
        String nick = sanitizeNick(nickInput != null ? nickInput.getText().toString() : "");
        if (nick.isEmpty()) {
            Toast.makeText(this, "Введи никнейм перед входом", Toast.LENGTH_SHORT).show();
            if (nickInput != null) nickInput.requestFocus();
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
                + "\"port\":" + port + "}\n"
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
