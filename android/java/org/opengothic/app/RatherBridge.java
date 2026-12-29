package org.opengothic.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.content.SharedPreferences;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.graphics.Rect;
import android.os.Build;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;

/** Native Android chat bar, kick screen, and custom RP dialog system for Rather. */
public final class RatherBridge {
    private static volatile WeakReference<Activity> activityRef = new WeakReference<>(null);
    private static volatile boolean chatDialogOpen = false;
    private static volatile Dialog chatDialog = null;
    private static volatile boolean kickDialogOpen = false;
    private static volatile boolean customDialogOpen = false;
    private static volatile boolean pauseDialogOpen = false;
    private static volatile String launchNick = "";
    private static volatile String launchServer = "";
    private static volatile String launchIniPath = "";

    // Unified Rather RP Gothic Launcher Palette (Obsidian / Ivory / Muted Gold)
    private static final int COL_BG       = 0xF5090B0C;
    private static final int COL_CARD     = 0xFF121517;
    private static final int COL_STROKE   = 0x66E2D6BE;
    private static final int COL_GOLD     = 0xFFC6B48C;
    private static final int COL_ACCENT   = 0xFF282217;
    private static final int COL_ACCENT_S = 0xFFC6B48C;
    private static final int COL_DANGER   = 0xFF3E1F1D;
    private static final int COL_DANGER_S = 0xFFC2786E;
    private static final int COL_TEXT     = 0xFFEBE4D6;
    private static final int COL_MUTED    = 0xFF9D9A92;

    private RatherBridge() {}

    static void init(Activity activity) {
        activityRef = new WeakReference<>(activity);
        chatDialogOpen = false;
        kickDialogOpen = false;
        customDialogOpen = false;
        pauseDialogOpen = false;
        launchNick = "";
        launchServer = "";
        launchIniPath = "";
        if (activity != null && activity.getIntent() != null) {
            String n = activity.getIntent().getStringExtra("rather_nick");
            String s = activity.getIntent().getStringExtra("rather_server");
            String p = activity.getIntent().getStringExtra("rather_ini_path");
            if (n != null && !n.trim().isEmpty()) launchNick = n.trim();
            if (s != null && !s.trim().isEmpty()) launchServer = s.trim();
            if (p != null && !p.trim().isEmpty()) launchIniPath = p.trim();
        }
        if (activity != null && (launchNick.isEmpty() || launchServer.isEmpty() || launchIniPath.isEmpty())) {
            try {
                File f = new File(activity.getFilesDir(), "rather_launch.json");
                if (f.isFile()) {
                    StringBuilder sb = new StringBuilder();
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = r.readLine()) != null) sb.append(line);
                    }
                    JSONObject j = new JSONObject(sb.toString());
                    if (launchNick.isEmpty()) launchNick = j.optString("nick", "").trim();
                    if (launchServer.isEmpty()) launchServer = j.optString("server", "").trim();
                    if (launchIniPath.isEmpty()) launchIniPath = j.optString("ini", "").trim();
                }
            } catch (Exception ignored) {}
        }
    }

    private static native void nativeOnChatSend(String text);
    private static native void nativeOnDialogResult(String jsonResult);
    private static native void nativeOnReconnect();
    private static native void nativeOnChatScroll(int delta);
    private static native void nativeOnChatSizeChanged(int pct);
    private static native void nativeSetMobileSetting(String key, int val);
    private static native void nativeSetSetting(String section, String key, String val, int kind);

    private static Typeface fontRegular = null;
    private static Typeface fontBold = null;

    private static Typeface font(Context c, boolean bold) {
        try {
            if (bold) {
                if (fontBold == null) fontBold = Typeface.createFromAsset(c.getAssets(), "fonts/CormorantInfant-Bold.ttf");
                return fontBold;
            } else {
                if (fontRegular == null) fontRegular = Typeface.createFromAsset(c.getAssets(), "fonts/CormorantInfant-SemiBold.ttf");
                return fontRegular;
            }
        } catch (Exception ignored) {
            return Typeface.create("serif", bold ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    public static String getSavedNick() {
        if (launchNick != null && !launchNick.isEmpty()) return launchNick;
        Activity act = activityRef.get();
        if (act == null) return "";
        SharedPreferences prefs = act.getSharedPreferences(SteamBridge.PREFS, Context.MODE_PRIVATE);
        return prefs.getString("rather_nick", "");
    }

    public static String getSavedServer() {
        if (launchServer != null && !launchServer.isEmpty()) return launchServer;
        Activity act = activityRef.get();
        if (act == null) return "";
        SharedPreferences prefs = act.getSharedPreferences(SteamBridge.PREFS, Context.MODE_PRIVATE);
        return prefs.getString("rather_server", "");
    }

    private static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    private static GradientDrawable box(int fill, int stroke, int rad, int strokePx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (strokePx > 0) d.setStroke(strokePx, stroke);
        d.setCornerRadius(rad);
        return d;
    }

    private static RippleDrawable rippleBox(int fill, int stroke, int rad, int strokePx) {
        GradientDrawable base = box(fill, stroke, rad, strokePx);
        return new RippleDrawable(ColorStateList.valueOf(0x33C6B48C), base, null);
    }

    private static void pressAnim(View v) {
        v.setOnTouchListener((view, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(0.96f).scaleY(0.96f).setDuration(80).start();
            } else if (ev.getAction() == MotionEvent.ACTION_UP || ev.getAction() == MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
            }
            return false;
        });
    }

    static boolean isChatOverlayOpen() {
        return chatDialogOpen && chatDialog != null && chatDialog.isShowing();
    }

    static void closeChatOverlay(final Activity act) {
        if (act == null) {
            chatDialogOpen = false;
            chatDialog = null;
            return;
        }
        act.runOnUiThread(() -> {
            Dialog d = chatDialog;
            chatDialog = null;
            chatDialogOpen = false;
            if (d != null) {
                try {
                    if (d.getCurrentFocus() != null) {
                        InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
                        if (imm != null) imm.hideSoftInputFromWindow(d.getCurrentFocus().getWindowToken(), 0);
                    }
                } catch (Exception ignored) {}
                try { if (d.isShowing()) d.dismiss(); } catch (Exception ignored) {}
            }
            SystemUi.hideBars(act);
        });
    }

    public static void copyToClipboard(final String text) {
        final Activity act = activityRef.get();
        if (act == null || act.isFinishing() || text == null) return;
        act.runOnUiThread(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Rather RP", text));
                    Toast.makeText(act, "Координаты скопированы в буфер обмена", Toast.LENGTH_SHORT).show();
                }
            } catch (Exception ignored) {}
        });
    }

    public static void openChatInput() {
        final Activity act = activityRef.get();
        if (act == null || act.isFinishing() || chatDialogOpen)
            return;
        chatDialogOpen = true;
        act.runOnUiThread(() -> {
            if (act.isFinishing()) {
                chatDialogOpen = false;
                return;
            }
            try {
                final Dialog dlg = new Dialog(act, android.R.style.Theme_Translucent_NoTitleBar);
                dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
                dlg.setCancelable(true);
                dlg.setCanceledOnTouchOutside(true);

                // Transparent fullscreen root; WindowManager resizes Dialog window above IME keyboard automatically!
                FrameLayout container = new FrameLayout(act);
                container.setBackgroundColor(0x00000000);
                container.setClickable(true);
                container.setOnClickListener(v -> closeChatOverlay(act));

                LinearLayout root = new LinearLayout(act);
                root.setOrientation(LinearLayout.HORIZONTAL);
                root.setGravity(Gravity.CENTER_VERTICAL);
                root.setClickable(true);
                root.setPadding(dp(act, 10), dp(act, 7), dp(act, 10), dp(act, 7));
                root.setBackground(box(0xF2090B0C, 0x99C6B48C, dp(act, 8), dp(act, 1)));

                Button upBtn = new Button(act);
                upBtn.setText("▲");
                upBtn.setTextSize(13);
                upBtn.setTextColor(COL_GOLD);
                upBtn.setBackground(rippleBox(0xE614181B, COL_STROKE, dp(act, 6), dp(act, 1)));
                upBtn.setPadding(dp(act, 12), dp(act, 7), dp(act, 12), dp(act, 7));
                upBtn.setMinWidth(0); upBtn.setMinimumWidth(0);
                upBtn.setMinHeight(0); upBtn.setMinimumHeight(0);
                pressAnim(upBtn);
                upBtn.setOnClickListener(v -> nativeOnChatScroll(3));
                LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(-2, -2);
                upLp.setMargins(0, 0, dp(act, 5), 0);
                root.addView(upBtn, upLp);

                Button dnBtn = new Button(act);
                dnBtn.setText("▼");
                dnBtn.setTextSize(13);
                dnBtn.setTextColor(COL_GOLD);
                dnBtn.setBackground(rippleBox(0xE614181B, COL_STROKE, dp(act, 6), dp(act, 1)));
                dnBtn.setPadding(dp(act, 12), dp(act, 7), dp(act, 12), dp(act, 7));
                dnBtn.setMinWidth(0); dnBtn.setMinimumWidth(0);
                dnBtn.setMinHeight(0); dnBtn.setMinimumHeight(0);
                pressAnim(dnBtn);
                dnBtn.setOnClickListener(v -> nativeOnChatScroll(-3));
                LinearLayout.LayoutParams dnLp = new LinearLayout.LayoutParams(-2, -2);
                dnLp.setMargins(0, 0, dp(act, 8), 0);
                root.addView(dnBtn, dnLp);

                final EditText input = new EditText(act);
                input.setSingleLine(true);
                input.setFocusable(true);
                input.setFocusableInTouchMode(true);
                input.setHint("Написать в чат или /команду...");
                input.setTextSize(17.5f);
                input.setTypeface(font(act, false));
                input.setTextColor(COL_TEXT);
                input.setHintTextColor(COL_MUTED);
                input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
                input.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
                input.setBackground(box(0xE00C0F11, COL_STROKE, dp(act, 6), dp(act, 1)));
                input.setPadding(dp(act, 14), dp(act, 8), dp(act, 14), dp(act, 8));
                LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.f);
                ip.setMargins(0, 0, dp(act, 8), 0);
                root.addView(input, ip);

                Button sendBtn = new Button(act);
                sendBtn.setText("➤");
                sendBtn.setAllCaps(false);
                sendBtn.setTextSize(16);
                sendBtn.setTypeface(font(act, true));
                sendBtn.setTextColor(0xFFF5EFE2);
                sendBtn.setBackground(rippleBox(COL_ACCENT, COL_ACCENT_S, dp(act, 6), dp(act, 1)));
                sendBtn.setPadding(dp(act, 16), dp(act, 7), dp(act, 16), dp(act, 7));
                sendBtn.setMinWidth(0); sendBtn.setMinimumWidth(0);
                sendBtn.setMinHeight(0); sendBtn.setMinimumHeight(0);
                pressAnim(sendBtn);
                root.addView(sendBtn, new LinearLayout.LayoutParams(-2, -2));

                Button closeBtn = new Button(act);
                closeBtn.setText("✕");
                closeBtn.setTextSize(13);
                closeBtn.setTextColor(COL_MUTED);
                closeBtn.setBackground(rippleBox(0xCC14181B, COL_STROKE, dp(act, 6), dp(act, 1)));
                closeBtn.setPadding(dp(act, 11), dp(act, 7), dp(act, 11), dp(act, 7));
                closeBtn.setMinWidth(0); closeBtn.setMinimumWidth(0);
                closeBtn.setMinHeight(0); closeBtn.setMinimumHeight(0);
                pressAnim(closeBtn);
                closeBtn.setOnClickListener(v -> closeChatOverlay(act));
                LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(-2, -2);
                clLp.setMargins(dp(act, 6), 0, 0, 0);
                root.addView(closeBtn, clLp);

                final Runnable doSend = () -> {
                    String txt = input.getText().toString().trim();
                    closeChatOverlay(act);
                    if (!txt.isEmpty())
                        nativeOnChatSend(txt);
                };
                sendBtn.setOnClickListener(v -> doSend.run());
                input.setOnEditorActionListener((v, actionId, event) -> {
                    if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                        doSend.run();
                        return true;
                    }
                    return false;
                });

                final FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
                );
                barLp.setMargins(dp(act, 14), dp(act, 8), dp(act, 14), dp(act, 10));
                container.addView(root, barLp);

                // Extra edge-to-edge IME inset guard for Android 15/16 devices
                if (Build.VERSION.SDK_INT >= 30) {
                    container.setOnApplyWindowInsetsListener((v, insets) -> {
                        int imeB = insets.getInsets(WindowInsets.Type.ime()).bottom;
                        int navB = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                        int padB = Math.max(0, imeB - navB);
                        if (container.getPaddingBottom() != padB) {
                            container.setPadding(0, 0, 0, padB);
                        }
                        return insets;
                    });
                }

                dlg.setContentView(container, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                ));
                Window w = dlg.getWindow();
                if (w != null) {
                    w.setBackgroundDrawableResource(android.R.color.transparent);
                    w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND
                            | WindowManager.LayoutParams.FLAG_FULLSCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
                    w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
                    w.setGravity(Gravity.BOTTOM);
                    w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                            | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
                }
                dlg.setOnDismissListener(d -> {
                    chatDialog = null;
                    chatDialogOpen = false;
                    SystemUi.hideBars(act);
                });

                chatDialog = dlg;
                dlg.show();

                input.post(() -> {
                    input.requestFocus();
                    try {
                        InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
                        if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_FORCED);
                    } catch (Exception ignored) {}
                });
            } catch (Throwable ignored) {
                chatDialog = null;
                chatDialogOpen = false;
            }
        });
    }

    public static void showDialog(final String jsonStr) {
        final Activity act = activityRef.get();
        if (act == null || act.isFinishing() || customDialogOpen)
            return;
        customDialogOpen = true;
        act.runOnUiThread(() -> {
            if (act.isFinishing()) {
                customDialogOpen = false;
                return;
            }
            try {
                final JSONObject cfg = new JSONObject(jsonStr);
                final String id       = cfg.optString("id", "dialog");
                final String type     = cfg.optString("type", "info");
                final String title    = cfg.optString("title", "Rather");
                final String subtitle = cfg.optString("subtitle", cfg.optString("text", ""));
                final String okText   = cfg.optString("ok", "Выбрать");
                final String cancelTx = cfg.optString("cancel", "Закрыть");

                LinearLayout root = new LinearLayout(act);
                root.setOrientation(LinearLayout.VERTICAL);
                root.setPadding(dp(act, 20), dp(act, 18), dp(act, 20), dp(act, 16));
                root.setBackground(box(COL_BG, COL_STROKE, dp(act, 18), dp(act, 1)));

                TextView tvTitle = new TextView(act);
                tvTitle.setText(title);
                tvTitle.setTextSize(18);
                tvTitle.setTypeface(font(act, true));
                tvTitle.setTextColor(COL_TEXT);
                root.addView(tvTitle);

                if (!subtitle.isEmpty()) {
                    TextView tvSub = new TextView(act);
                    tvSub.setText(subtitle);
                    tvSub.setTextSize(13);
                    tvSub.setTextColor(COL_MUTED);
                    tvSub.setPadding(0, dp(act, 6), 0, dp(act, 12));
                    root.addView(tvSub);
                }

                final AlertDialog dlg = new AlertDialog.Builder(act)
                        .setView(root)
                        .setCancelable(true)
                        .create();

                final boolean[] answered = {false};
                final Runnable sendCancel = () -> {
                    if (answered[0]) return;
                    answered[0] = true;
                    try {
                        JSONObject res = new JSONObject();
                        res.put("id", id);
                        res.put("button", 0);
                        res.put("index", -1);
                        res.put("itemId", "");
                        res.put("input", "");
                        nativeOnDialogResult(res.toString());
                    } catch (Exception ignored) {}
                };

                EditText inputField = null;

                if ("list".equals(type)) {
                    ScrollView sv = new ScrollView(act);
                    LinearLayout list = new LinearLayout(act);
                    list.setOrientation(LinearLayout.VERTICAL);
                    sv.addView(list);
                    LinearLayout.LayoutParams svp = new LinearLayout.LayoutParams(-1, dp(act, 175));
                    svp.setMargins(0, dp(act, 4), 0, dp(act, 12));
                    root.addView(sv, svp);

                    JSONArray items = cfg.optJSONArray("items");
                    if (items != null) {
                        for (int i = 0; i < items.length(); ++i) {
                            final int idx = i;
                            JSONObject it = items.optJSONObject(i);
                            final String itemId    = it != null ? it.optString("id", String.valueOf(i)) : String.valueOf(i);
                            final String itemTitle = it != null ? it.optString("title", items.optString(i)) : items.optString(i);
                            final String itemSub   = it != null ? it.optString("sub", "") : "";

                            LinearLayout row = new LinearLayout(act);
                            row.setOrientation(LinearLayout.VERTICAL);
                            row.setPadding(dp(act, 14), dp(act, 10), dp(act, 14), dp(act, 10));
                            row.setBackground(rippleBox(COL_CARD, COL_STROKE, dp(act, 12), dp(act, 1)));
                            pressAnim(row);

                            TextView rt = new TextView(act);
                            rt.setText(itemTitle);
                            rt.setTextSize(14);
                            rt.setTypeface(font(act, true));
                            rt.setTextColor(COL_TEXT);
                            row.addView(rt);

                            if (!itemSub.isEmpty()) {
                                TextView rs = new TextView(act);
                                rs.setText(itemSub);
                                rs.setTextSize(12);
                                rs.setTextColor(COL_GOLD);
                                row.addView(rs);
                            }

                            row.setOnClickListener(v -> {
                                answered[0] = true;
                                dlg.dismiss();
                                try {
                                    JSONObject res = new JSONObject();
                                    res.put("id", id);
                                    res.put("button", 1);
                                    res.put("index", idx);
                                    res.put("itemId", itemId);
                                    res.put("input", "");
                                    nativeOnDialogResult(res.toString());
                                } catch (Exception ignored) {}
                            });

                            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
                            rp.setMargins(0, 0, 0, dp(act, 8));
                            list.addView(row, rp);
                        }
                    }
                } else if ("input".equals(type)) {
                    inputField = new EditText(act);
                    inputField.setSingleLine(true);
                    inputField.setHint(cfg.optString("hint", "Введите значение..."));
                    inputField.setTextColor(COL_TEXT);
                    inputField.setHintTextColor(0xFF6F8483);
                    inputField.setBackground(box(0xCC0A0F12, COL_STROKE, dp(act, 10), dp(act, 1)));
                    inputField.setPadding(dp(act, 12), dp(act, 10), dp(act, 12), dp(act, 10));
                    LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(-1, -2);
                    ip.setMargins(0, dp(act, 4), 0, dp(act, 14));
                    root.addView(inputField, ip);
                }

                final EditText finalInput = inputField;
                LinearLayout btns = new LinearLayout(act);
                btns.setOrientation(LinearLayout.HORIZONTAL);
                btns.setGravity(Gravity.END);

                Button btnCancel = new Button(act);
                btnCancel.setText(cancelTx);
                btnCancel.setAllCaps(false);
                btnCancel.setTextColor(COL_MUTED);
                btnCancel.setBackground(rippleBox(COL_CARD, COL_STROKE, dp(act, 10), dp(act, 1)));
                btnCancel.setPadding(dp(act, 16), dp(act, 8), dp(act, 16), dp(act, 8));
                pressAnim(btnCancel);
                btnCancel.setOnClickListener(v -> {
                    dlg.dismiss();
                    sendCancel.run();
                });
                btns.addView(btnCancel);

                if (!"list".equals(type)) {
                    Button btnOk = new Button(act);
                    btnOk.setText(okText);
                    btnOk.setAllCaps(false);
                    btnOk.setTextColor(0xFFF0F6F4);
                    btnOk.setTypeface(font(act, true));
                    btnOk.setBackground(rippleBox(COL_ACCENT, COL_ACCENT_S, dp(act, 10), dp(act, 1)));
                    btnOk.setPadding(dp(act, 18), dp(act, 8), dp(act, 18), dp(act, 8));
                    pressAnim(btnOk);
                    LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(-2, -2);
                    op.setMargins(dp(act, 10), 0, 0, 0);
                    btnOk.setOnClickListener(v -> {
                        answered[0] = true;
                        String val = finalInput != null ? finalInput.getText().toString().trim() : "";
                        dlg.dismiss();
                        try {
                            JSONObject res = new JSONObject();
                            res.put("id", id);
                            res.put("button", 1);
                            res.put("index", 0);
                            res.put("itemId", "");
                            res.put("input", val);
                            nativeOnDialogResult(res.toString());
                        } catch (Exception ignored) {}
                    });
                    btns.addView(btnOk, op);
                }
                root.addView(btns);

                dlg.setOnDismissListener(d -> {
                    customDialogOpen = false;
                    sendCancel.run();
                    SystemUi.hideBars(act);
                });
                if (dlg.getWindow() != null)
                    dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
                dlg.show();
            } catch (Exception e) {
                customDialogOpen = false;
            }
        });
    }

    public static void showKickDialog(final String title, final String message) {
        final Activity act = activityRef.get();
        if (act == null || act.isFinishing() || kickDialogOpen)
            return;
        kickDialogOpen = true;
        act.runOnUiThread(() -> {
            if (act.isFinishing()) {
                kickDialogOpen = false;
                return;
            }
            LinearLayout boxLayout = new LinearLayout(act);
            boxLayout.setOrientation(LinearLayout.VERTICAL);
            boxLayout.setPadding(dp(act, 22), dp(act, 18), dp(act, 22), dp(act, 16));
            boxLayout.setBackground(box(COL_BG, COL_STROKE, dp(act, 18), dp(act, 1)));

            TextView tvTitle = new TextView(act);
            tvTitle.setText(title == null || title.isEmpty() ? "Нет соединения" : title);
            tvTitle.setTextSize(18);
            tvTitle.setTypeface(font(act, true));
            tvTitle.setTextColor(COL_TEXT);
            boxLayout.addView(tvTitle);

            TextView tvMsg = new TextView(act);
            tvMsg.setText(message == null || message.isEmpty() ? "Сервер недоступен или нет подключения к интернету." : message);
            tvMsg.setTextSize(13);
            tvMsg.setTextColor(COL_MUTED);
            tvMsg.setPadding(0, dp(act, 8), 0, dp(act, 16));
            boxLayout.addView(tvMsg);

            LinearLayout btns = new LinearLayout(act);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            btns.setGravity(Gravity.END);

            Button retry = new Button(act);
            retry.setText("Повторить");
            retry.setAllCaps(false);
            retry.setTextColor(COL_TEXT);
            retry.setBackground(rippleBox(COL_CARD, COL_STROKE, dp(act, 10), dp(act, 1)));
            retry.setPadding(dp(act, 16), dp(act, 8), dp(act, 16), dp(act, 8));
            pressAnim(retry);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-2, -2);
            rp.setMargins(0, 0, dp(act, 10), 0);
            btns.addView(retry, rp);

            Button exit = new Button(act);
            exit.setText("Выйти в лаунчер");
            exit.setAllCaps(false);
            exit.setTextColor(0xFFF0E8E8);
            exit.setTypeface(font(act, true));
            exit.setBackground(rippleBox(COL_DANGER, COL_DANGER_S, dp(act, 10), dp(act, 1)));
            exit.setPadding(dp(act, 16), dp(act, 8), dp(act, 16), dp(act, 8));
            pressAnim(exit);
            btns.addView(exit);
            boxLayout.addView(btns);

            final AlertDialog dlg = new AlertDialog.Builder(act)
                    .setView(boxLayout)
                    .setCancelable(false)
                    .create();

            retry.setOnClickListener(v -> {
                dlg.dismiss();
                kickDialogOpen = false;
                SystemUi.hideBars(act);
                nativeOnReconnect();
            });
            exit.setOnClickListener(v -> {
                dlg.dismiss();
                kickDialogOpen = false;
                act.finish();
            });
            if (dlg.getWindow() != null)
                dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dlg.show();
        });
    }

    private static File activeIniFile(Activity act) {
        if (launchIniPath != null && !launchIniPath.isEmpty()) {
            return new File(launchIniPath);
        }
        File dir = WorkDir.current(act);
        if (dir == null) dir = act.getFilesDir();
        return new File(dir, "Gothic.ini");
    }

    private static int readMobileIni(Activity act, String key, int def) {
        File f = activeIniFile(act);
        if (!f.exists()) return def;
        boolean inSec = false;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String t = line.trim();
                if (t.startsWith("[") && t.endsWith("]")) {
                    inSec = t.equalsIgnoreCase("[MOBILE]");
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

    private static String readIniStr(Activity act, String section, String key, String def) {
        File f = activeIniFile(act);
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

    private static float readIniFloat(Activity act, String section, String key, float def) {
        try {
            return Float.parseFloat(readIniStr(act, section, key, String.valueOf(def)));
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    private static void writeSettingInt(Activity act, String section, String key, int val) {
        File f = activeIniFile(act);
        writeIniKeyToFile(f, section, key, String.valueOf(val));
        if ("MOBILE".equalsIgnoreCase(section)) {
            writeIniKeyToFile(f, "MOBILE", "version", "12");
        }
        try { nativeSetSetting(section, key, String.valueOf(val), 0); } catch (Throwable ignored) {}
    }

    private static void writeSettingFloat(Activity act, String section, String key, String valStr) {
        File f = activeIniFile(act);
        writeIniKeyToFile(f, section, key, valStr);
        try { nativeSetSetting(section, key, valStr, 1); } catch (Throwable ignored) {}
    }

    private static void writeMobileIni(Activity act, String key, int val) {
        writeSettingInt(act, "MOBILE", key, val);
    }

    private static void applySafeModeLive(Activity act, boolean enable) {
        if (enable) {
            writeSettingInt(act, "MOBILE", "safemode", 1);
            writeSettingInt(act, "MOBILE", "resolution", 25);
            writeSettingInt(act, "MOBILE", "shadows", 0);
            writeSettingInt(act, "MOBILE", "effects", 0);
            writeSettingInt(act, "MOBILE", "fps", 30);
            writeSettingInt(act, "MOBILE", "reflections", 0);
            writeSettingInt(act, "MOBILE", "rain", 0);
            writeSettingInt(act, "MOBILE", "wetground", 0);
            writeSettingInt(act, "PERFORMANCE", "sightValue", 1);
            writeSettingFloat(act, "ENGINE", "zVobFarClipZScale", "0.4");
            writeSettingInt(act, "ENGINE", "zEnvMappingEnabled", 0);
            writeSettingInt(act, "ENGINE", "zCloudShadowScale", 0);
            writeSettingInt(act, "ENGINE", "zWaterAniEnabled", 0);
            writeSettingInt(act, "ENGINE", "zWindEnabled", 0);
            writeSettingInt(act, "RENDERER_D3D", "zFogRadial", 0);
            writeSettingFloat(act, "INTERNAL", "texDetailIndex", "0.25");
        } else {
            writeSettingInt(act, "MOBILE", "safemode", 0);
            writeSettingInt(act, "MOBILE", "resolution", 50);
            writeSettingInt(act, "MOBILE", "shadows", 256);
            writeSettingInt(act, "MOBILE", "effects", 0);
            writeSettingInt(act, "MOBILE", "fps", 30);
            writeSettingInt(act, "MOBILE", "reflections", 1);
            writeSettingInt(act, "MOBILE", "rain", 2);
            writeSettingInt(act, "MOBILE", "wetground", 2);
            writeSettingInt(act, "PERFORMANCE", "sightValue", 4);
            writeSettingFloat(act, "ENGINE", "zVobFarClipZScale", "1.0");
            writeSettingInt(act, "ENGINE", "zEnvMappingEnabled", 1);
            writeSettingInt(act, "ENGINE", "zCloudShadowScale", 1);
            writeSettingInt(act, "ENGINE", "zWaterAniEnabled", 1);
            writeSettingInt(act, "ENGINE", "zWindEnabled", 1);
            writeSettingInt(act, "RENDERER_D3D", "zFogRadial", 1);
            writeSettingFloat(act, "INTERNAL", "texDetailIndex", "1.0");
        }
    }

    private static void writeIniKeyToFile(File f, String section, String key, String val) {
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

    private static int readIniInt(Activity act, String section, String key, int defVal) {
        String s = readIniStr(act, section, key, "");
        if (s == null || s.isEmpty()) return defVal;
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return defVal; }
    }

    private static String sightLabel(int v) {
        int pct = Math.max(20, Math.min(300, 20 + v * 20));
        return pct + "%";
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

    private static void showInGameSettings(final Activity act) {
        showInGameSettings(act, 0);
    }

    private static void showInGameSettings(final Activity act, final int activeTab) {
        if (act == null || act.isFinishing()) return;
        final boolean safe = readMobileIni(act, "safemode", 0) != 0;
        final int rawRes   = readMobileIni(act, "resolution", 50);
        final int res      = (rawRes == 25 || rawRes == 50 || rawRes == 75 || rawRes == 100) ? rawRes : 50;
        final int sh       = sanitizeShadow(readMobileIni(act, "shadows", 256));
        final int ssao     = readMobileIni(act, "effects", 0);
        final int rawFps   = readMobileIni(act, "fps", 30);
        final int fps      = (rawFps == 30 || rawFps == 45 || rawFps == 60) ? rawFps : 30;
        final int refl     = readMobileIni(act, "reflections", 1);
        final int rain     = readMobileIni(act, "rain", 2);
        final int wet      = readMobileIni(act, "wetground", 2);
        final int sight    = Math.max(0, Math.min(14, readIniInt(act, "PERFORMANCE", "sightValue", 4)));
        final float vobD   = readIniFloat(act, "ENGINE", "zVobFarClipZScale", 1.0f);
        final float texQ   = readIniFloat(act, "INTERNAL", "texDetailIndex", 1.0f);
        final int envMap   = readIniInt(act, "ENGINE", "zEnvMappingEnabled", 1);
        final int cloudSh  = readIniInt(act, "ENGINE", "zCloudShadowScale", 0);
        final int wind     = readIniInt(act, "ENGINE", "zWindEnabled", 1);
        final int sunRays  = readIniInt(act, "RENDERER_D3D", "zFogRadial", 1);
        final float bright = readIniFloat(act, "VIDEO", "zVidBrightness", 0.5f);
        final float gamma  = readIniFloat(act, "VIDEO", "zVidGamma", 0.5f);

        final int subNpc   = readIniInt(act, "GAME", "subTitles", 1);
        final int subHero  = readIniInt(act, "GAME", "subTitlesPlayer", 1);
        final int rawBtn   = readMobileIni(act, "buttons", 120);
        final int btn      = (rawBtn >= 60 && rawBtn <= 140) ? rawBtn : 120;
        final int rawOpa   = readMobileIni(act, "opacity", 100);
        final int opa      = (rawOpa >= 20 && rawOpa <= 100) ? rawOpa : 100;
        final int rawGui   = readMobileIni(act, "gui", 100);
        final int gui      = (rawGui >= 60 && rawGui <= 160) ? rawGui : 100;
        final int rawDlg   = readMobileIni(act, "dialogsize", 90);
        final int dlgSz    = (rawDlg >= 50 && rawDlg <= 150) ? rawDlg : 90;
        final int rawSens  = readMobileIni(act, "sensitivity", 100);
        final int sens     = (rawSens >= 60 && rawSens <= 180) ? rawSens : 100;
        final int vib      = readMobileIni(act, "vibration", 1);
        final int strf     = readMobileIni(act, "strafe", 1);
        final int lock     = readMobileIni(act, "autolock", 0);
        final int rawCsz   = readMobileIni(act, "chatsize", 100);
        final int csz      = (rawCsz >= 70 && rawCsz <= 150) ? rawCsz : 100;

        final int sfxOn    = readIniInt(act, "SOUND", "soundEnabled", 1);
        final int musOn    = readIniInt(act, "SOUND", "musicEnabled", 1);
        final int sfxPct   = Math.round(Math.max(0f, Math.min(1f, readIniFloat(act, "SOUND", "soundVolume", 0.5f))) * 100f);
        final int musPct   = Math.round(Math.max(0f, Math.min(1f, readIniFloat(act, "SOUND", "musicVolume", 0.5f))) * 100f);

        final String[] rainNames = {"Выкл", "Слабый", "Обычный", "Сильный"};
        final String[] wetNames  = {"Выкл", "Тёмная", "С отражениями"};

        final LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(act, 16), dp(act, 14), dp(act, 16), dp(act, 14));
        root.setBackground(box(COL_CARD, COL_GOLD, dp(act, 4), Math.max(1, dp(act, 1))));

        final TextView title = new TextView(act);
        title.setText("НАСТРОЙКИ RATHER");
        title.setTextColor(COL_GOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTypeface(font(act, true));
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        title.setLetterSpacing(0.08f);
        root.addView(title);

        final TextView sub = new TextView(act);
        sub.setText("Все настройки применяются сразу и сохраняются в Gothic.ini");
        sub.setTextColor(COL_MUTED);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        sub.setTypeface(font(act, false));
        sub.setGravity(Gravity.CENTER_HORIZONTAL);
        sub.setPadding(0, dp(act, 2), 0, dp(act, 8));
        root.addView(sub);

        final AlertDialog dlg = new AlertDialog.Builder(act)
                .setView(root)
                .setCancelable(true)
                .create();

        // Tab pills row: Графика | Игра и субтитры | Звук
        final LinearLayout tabsRow = new LinearLayout(act);
        tabsRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] tabTitles = {"Графика", "Игра и HUD", "Звук"};
        for (int ti = 0; ti < tabTitles.length; ++ti) {
            final int tabIdx = ti;
            final boolean sel = (activeTab == tabIdx);
            final Button tb = new Button(act);
            tb.setText(tabTitles[ti]);
            tb.setAllCaps(false);
            tb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tb.setTypeface(font(act, sel));
            tb.setTextColor(sel ? COL_BG : COL_TEXT);
            tb.setBackground(rippleBox(sel ? COL_GOLD : COL_ACCENT, sel ? COL_GOLD : COL_STROKE, dp(act, 3), Math.max(1, dp(act, 1))));
            tb.setPadding(dp(act, 6), dp(act, 6), dp(act, 6), dp(act, 6));
            tb.setMinHeight(0); tb.setMinimumHeight(0);
            pressAnim(tb);
            tb.setOnClickListener(v -> {
                dlg.dismiss();
                showInGameSettings(act, tabIdx);
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (ti > 0) tlp.leftMargin = dp(act, 6);
            tabsRow.addView(tb, tlp);
        }
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(-1, -2);
        trLp.bottomMargin = dp(act, 8);
        root.addView(tabsRow, trLp);

        final ScrollView scroll = new ScrollView(act);
        final LinearLayout list = new LinearLayout(act);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new ViewGroup.LayoutParams(-1, -2));

        final Runnable reopen = () -> {
            dlg.dismiss();
            showInGameSettings(act, activeTab);
        };

        final java.util.function.BiConsumer<String, Runnable> addRow = (label, action) -> {
            final Button b = new Button(act);
            b.setText(label);
            b.setAllCaps(false);
            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            b.setTextColor(COL_TEXT);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            b.setTypeface(font(act, false));
            b.setBackground(rippleBox(0xFF171A1C, COL_STROKE, dp(act, 3), Math.max(1, dp(act, 1))));
            b.setPadding(dp(act, 14), dp(act, 9), dp(act, 14), dp(act, 9));
            b.setMinHeight(0); b.setMinimumHeight(0);
            pressAnim(b);
            b.setOnClickListener(v -> {
                action.run();
                reopen.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(act, 5);
            list.addView(b, lp);
        };

        final java.util.function.Consumer<String> addSection = (hdr) -> {
            final TextView tv = new TextView(act);
            tv.setText(hdr);
            tv.setTextColor(COL_GOLD);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            tv.setTypeface(font(act, true));
            tv.setLetterSpacing(0.08f);
            tv.setPadding(dp(act, 2), dp(act, 8), 0, dp(act, 4));
            list.addView(tv);
        };

        if (activeTab == 0) {
            final Button safeBtn = new Button(act);
            safeBtn.setText("Безопасный режим: " + (safe ? "ВКЛ (мин. графика)" : "Выкл"));
            safeBtn.setAllCaps(false);
            safeBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            safeBtn.setTextColor(safe ? COL_TEXT : COL_GOLD);
            safeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            safeBtn.setTypeface(font(act, true));
            safeBtn.setBackground(rippleBox(safe ? COL_DANGER : COL_ACCENT, safe ? COL_DANGER_S : COL_GOLD, dp(act, 3), Math.max(1, dp(act, 1))));
            safeBtn.setPadding(dp(act, 14), dp(act, 10), dp(act, 14), dp(act, 10));
            safeBtn.setMinHeight(0); safeBtn.setMinimumHeight(0);
            pressAnim(safeBtn);
            safeBtn.setOnClickListener(v -> {
                applySafeModeLive(act, !safe);
                Toast.makeText(act, !safe ? "Безопасный режим включён" : "Безопасный режим выключен", Toast.LENGTH_SHORT).show();
                reopen.run();
            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
            slp.bottomMargin = dp(act, 6);
            list.addView(safeBtn, slp);

            final Runnable clearSafe = () -> { if (safe) writeSettingInt(act, "MOBILE", "safemode", 0); };

            addSection.accept("ОСНОВНАЯ ГРАФИКА И МИР");
            addRow.accept("3D-разрешение: " + res + "%", () -> { clearSafe.run(); writeMobileIni(act, "resolution", res == 25 ? 50 : res == 50 ? 75 : res == 75 ? 100 : 25); });
            addRow.accept("Прорисовка мира: " + sightLabel(sight), () -> { clearSafe.run(); writeSettingInt(act, "PERFORMANCE", "sightValue", nextSight(sight)); });
            addRow.accept("Прорисовка объектов: " + vobDistLabel(vobD), () -> { clearSafe.run(); writeSettingFloat(act, "ENGINE", "zVobFarClipZScale", nextVobDist(vobD)); });
            addRow.accept("Качество текстур: " + texLabel(texQ), () -> { clearSafe.run(); writeSettingFloat(act, "INTERNAL", "texDetailIndex", nextTex(texQ)); });
            addRow.accept("Тени: " + shadowLabel(sh), () -> { clearSafe.run(); writeMobileIni(act, "shadows", nextShadow(sh)); });
            addRow.accept("Лимит FPS: " + fps, () -> { clearSafe.run(); writeMobileIni(act, "fps", fps == 30 ? 45 : fps == 45 ? 60 : 30); });

            addSection.accept("ЭФФЕКТЫ И ОСВЕЩЕНИЕ");
            addRow.accept("SSAO эффекты: " + (ssao != 0 ? "Вкл" : "Выкл"), () -> { clearSafe.run(); writeMobileIni(act, "effects", ssao != 0 ? 0 : 1); });
            addRow.accept("Отражения воды: " + (refl != 0 ? "Вкл" : "Выкл"), () -> { clearSafe.run(); writeMobileIni(act, "reflections", refl != 0 ? 0 : 1); });
            addRow.accept("Отражения окружения: " + (envMap != 0 ? "Вкл" : "Выкл"), () -> { clearSafe.run(); writeSettingInt(act, "ENGINE", "zEnvMappingEnabled", envMap != 0 ? 0 : 1); });
            addRow.accept("Тени облаков: " + (cloudSh != 0 ? "Вкл" : "Выкл"), () -> { clearSafe.run(); writeSettingInt(act, "ENGINE", "zCloudShadowScale", cloudSh != 0 ? 0 : 1); });
            addRow.accept("Ветер и листва: " + (wind != 0 ? "Вкл" : "Выкл"), () -> { clearSafe.run(); writeSettingInt(act, "ENGINE", "zWindEnabled", wind != 0 ? 0 : 1); });
            addRow.accept("Лучи солнца: " + (sunRays != 0 ? "Вкл" : "Выкл"), () -> { clearSafe.run(); writeSettingInt(act, "RENDERER_D3D", "zFogRadial", sunRays != 0 ? 0 : 1); });
            addRow.accept("Дождь: " + rainNames[Math.max(0, Math.min(3, rain))], () -> { clearSafe.run(); writeMobileIni(act, "rain", (rain + 1) % 4); });
            addRow.accept("Мокрая земля: " + wetNames[Math.max(0, Math.min(2, wet))], () -> { clearSafe.run(); writeMobileIni(act, "wetground", (wet + 1) % 3); });
            addRow.accept("Яркость: " + Math.round(bright * 100f) + "%", () -> writeSettingFloat(act, "VIDEO", "zVidBrightness", nextTone(bright)));
            addRow.accept("Гамма: " + Math.round(gamma * 100f) + "%", () -> writeSettingFloat(act, "VIDEO", "zVidGamma", nextTone(gamma)));
        } else if (activeTab == 1) {
            addSection.accept("СУБТИТРЫ (ОРИГ. ИГРА)");
            addRow.accept("Субтитры диалогов NPC: " + (subNpc != 0 ? "Вкл" : "Выкл"), () -> writeSettingInt(act, "GAME", "subTitles", subNpc != 0 ? 0 : 1));
            addRow.accept("Субтитры реплик героя: " + (subHero != 0 ? "Вкл" : "Выкл"), () -> writeSettingInt(act, "GAME", "subTitlesPlayer", subHero != 0 ? 0 : 1));

            addSection.accept("ИНТЕРФЕЙС И УПРАВЛЕНИЕ");
            addRow.accept("Размер шрифта чата: " + csz + "%", () -> writeMobileIni(act, "chatsize", csz >= 150 ? 70 : csz + 10));
            addRow.accept("Масштаб интерфейса: " + gui + "%", () -> writeMobileIni(act, "gui", gui >= 160 ? 60 : gui + 20));
            addRow.accept("Размер диалогов: " + dlgSz + "%", () -> writeMobileIni(act, "dialogsize", dlgSz < 90 ? 90 : dlgSz < 110 ? 110 : dlgSz < 130 ? 130 : 70));
            addRow.accept("Размер кнопок: " + btn + "%", () -> writeMobileIni(act, "buttons", btn < 80 ? 80 : btn < 100 ? 100 : btn < 120 ? 120 : btn < 140 ? 140 : 60));
            addRow.accept("Прозрачность кнопок: " + opa + "%", () -> writeMobileIni(act, "opacity", opa < 50 ? 50 : opa < 75 ? 75 : opa < 100 ? 100 : 30));
            addRow.accept("Чувствительность камеры: " + sens + "%", () -> writeMobileIni(act, "sensitivity", sens >= 180 ? 60 : sens + 20));
            addRow.accept("Кнопки стрейфа: " + (strf != 0 ? "Вкл" : "Выкл"), () -> writeMobileIni(act, "strafe", strf != 0 ? 0 : 1));
            addRow.accept("Автоприцел: " + (lock != 0 ? "Вкл" : "Выкл"), () -> writeMobileIni(act, "autolock", lock != 0 ? 0 : 1));
            addRow.accept("Вибрация: " + (vib != 0 ? "Вкл" : "Выкл"), () -> writeMobileIni(act, "vibration", vib != 0 ? 0 : 1));
        } else {
            addSection.accept("ЗВУК И МУЗЫКА");
            addRow.accept("Звуки игры: " + (sfxOn != 0 ? "Вкл" : "Выкл"), () -> writeSettingInt(act, "SOUND", "soundEnabled", sfxOn != 0 ? 0 : 1));
            addRow.accept("Громкость звуков: " + sfxPct + "%", () -> {
                int next = sfxPct >= 100 ? 0 : Math.min(100, ((sfxPct / 10) + 1) * 10);
                writeSettingFloat(act, "SOUND", "soundVolume", String.format(java.util.Locale.US, "%.2f", next / 100f));
            });
            addRow.accept("Музыка: " + (musOn != 0 ? "Вкл" : "Выкл"), () -> writeSettingInt(act, "SOUND", "musicEnabled", musOn != 0 ? 0 : 1));
            addRow.accept("Громкость музыки: " + musPct + "%", () -> {
                int next = musPct >= 100 ? 0 : Math.min(100, ((musPct / 10) + 1) * 10);
                writeSettingFloat(act, "SOUND", "musicVolume", String.format(java.util.Locale.US, "%.2f", next / 100f));
            });
        }

        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, dp(act, 290));
        scrollLp.bottomMargin = dp(act, 10);
        root.addView(scroll, scrollLp);

        final Button backBtn = new Button(act);
        backBtn.setText("Назад в меню");
        backBtn.setAllCaps(false);
        backBtn.setTextColor(COL_MUTED);
        backBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        backBtn.setTypeface(font(act, true));
        backBtn.setBackground(rippleBox(COL_BG, COL_STROKE, dp(act, 3), Math.max(1, dp(act, 1))));
        backBtn.setPadding(dp(act, 14), dp(act, 9), dp(act, 14), dp(act, 9));
        backBtn.setMinHeight(0); backBtn.setMinimumHeight(0);
        pressAnim(backBtn);
        backBtn.setOnClickListener(v -> {
            dlg.dismiss();
            pauseDialogOpen = false;
            showPauseMenu();
        });
        root.addView(backBtn, new LinearLayout.LayoutParams(-1, -2));

        dlg.setOnCancelListener(d -> {
            pauseDialogOpen = false;
            SystemUi.hideBars(act);
        });
        if (dlg.getWindow() != null)
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        dlg.show();
    }

    public static void showPauseMenu() {
        final Activity act = activityRef.get();
        if (act == null || act.isFinishing() || pauseDialogOpen || kickDialogOpen)
            return;
        pauseDialogOpen = true;
        act.runOnUiThread(() -> {
            if (act.isFinishing()) {
                pauseDialogOpen = false;
                return;
            }
            LinearLayout root = new LinearLayout(act);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(dp(act, 24), dp(act, 20), dp(act, 24), dp(act, 20));
            root.setBackground(box(COL_BG, COL_STROKE, dp(act, 8), dp(act, 1)));

            TextView tvTitle = new TextView(act);
            tvTitle.setText("RATHER RP");
            tvTitle.setTextSize(21);
            tvTitle.setTypeface(font(act, true));
            tvTitle.setTextColor(COL_GOLD);
            tvTitle.setGravity(Gravity.CENTER_HORIZONTAL);
            root.addView(tvTitle);

            String nick = getSavedNick();
            TextView tvSub = new TextView(act);
            tvSub.setText(nick.isEmpty() ? "Меню паузы" : ("Персонаж: " + nick));
            tvSub.setTextSize(13f);
            tvSub.setTextColor(COL_MUTED);
            tvSub.setGravity(Gravity.CENTER_HORIZONTAL);
            tvSub.setPadding(0, dp(act, 4), 0, dp(act, 16));
            root.addView(tvSub);

            final AlertDialog dlg = new AlertDialog.Builder(act)
                    .setView(root)
                    .setCancelable(true)
                    .create();

            final Runnable[] actions = {
                () -> { dlg.dismiss(); },
                () -> { dlg.dismiss(); showInGameSettings(act); },
                () -> { dlg.dismiss(); nativeOnReconnect(); },
                () -> { dlg.dismiss(); act.finish(); }
            };
            final String[] labels = {"Продолжить", "Настройки", "Переподключиться", "Выйти в лаунчер"};
            final int[] fills   = {COL_ACCENT, COL_CARD, COL_CARD, COL_DANGER};
            final int[] strokes = {COL_ACCENT_S, COL_STROKE, COL_STROKE, COL_DANGER_S};

            for (int i = 0; i < labels.length; ++i) {
                final int idx = i;
                Button b = new Button(act);
                b.setText(labels[i]);
                b.setAllCaps(false);
                b.setTextSize(15f);
                b.setTypeface(font(act, i == 0 || i == 3));
                b.setTextColor(i == 0 ? 0xFFF5EFE2 : COL_TEXT);
                b.setBackground(rippleBox(fills[i], strokes[i], dp(act, 6), dp(act, 1)));
                b.setPadding(dp(act, 16), dp(act, 10), dp(act, 16), dp(act, 10));
                b.setMinHeight(0);
                b.setMinimumHeight(0);
                pressAnim(b);
                b.setOnClickListener(v -> actions[idx].run());
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.setMargins(0, 0, 0, i == labels.length - 1 ? 0 : dp(act, 8));
                root.addView(b, lp);
            }

            dlg.setOnDismissListener(d -> {
                pauseDialogOpen = false;
                SystemUi.hideBars(act);
            });
            if (dlg.getWindow() != null)
                dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dlg.show();
        });
    }
}
