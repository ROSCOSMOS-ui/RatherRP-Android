package org.opengothic.app;

import android.app.Activity;
import android.app.AlertDialog;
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
    private static volatile View chatOverlayView = null;
    private static volatile ViewTreeObserver.OnGlobalLayoutListener chatLayoutListener = null;
    private static volatile boolean kickDialogOpen = false;
    private static volatile boolean customDialogOpen = false;
    private static volatile boolean pauseDialogOpen = false;
    private static volatile String launchNick = "";
    private static volatile String launchServer = "";
    private static volatile String launchIniPath = "";

    private static final int COL_BG       = 0xF011181C;
    private static final int COL_CARD     = 0xFF172126;
    private static final int COL_STROKE   = 0xFF4B6665;
    private static final int COL_ACCENT   = 0xFF45665E;
    private static final int COL_ACCENT_S = 0xFF7CA197;
    private static final int COL_TEXT     = 0xFFE2EAE8;
    private static final int COL_MUTED    = 0xFF8FA4A2;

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
    private static native void nativeOnOpenOriginalOptions();
    private static native void nativeSetMobileSetting(String key, int val);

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
        return new RippleDrawable(ColorStateList.valueOf(0x33A8C8C0), base, null);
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
        return chatDialogOpen && chatOverlayView != null;
    }

    static void closeChatOverlay(final Activity act) {
        if (act == null) {
            chatDialogOpen = false;
            chatOverlayView = null;
            return;
        }
        act.runOnUiThread(() -> {
            View overlay = chatOverlayView;
            ViewTreeObserver.OnGlobalLayoutListener listener = chatLayoutListener;
            chatOverlayView = null;
            chatLayoutListener = null;
            chatDialogOpen = false;
            try {
                View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
                if (decor != null && listener != null) {
                    decor.getViewTreeObserver().removeOnGlobalLayoutListener(listener);
                }
            } catch (Exception ignored) {}
            if (overlay != null) {
                try {
                    InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.hideSoftInputFromWindow(overlay.getWindowToken(), 0);
                } catch (Exception ignored) {}
                ViewGroup parent = (ViewGroup) overlay.getParent();
                if (parent != null) parent.removeView(overlay);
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
            ViewGroup decor = (ViewGroup) act.getWindow().getDecorView();
            if (decor == null) {
                chatDialogOpen = false;
                return;
            }

            // Fullscreen transparent catcher inside GameActivity window — never steals window focus, game keeps rendering live!
            FrameLayout container = new FrameLayout(act);
            container.setBackgroundColor(0x00000000);
            container.setClickable(true);
            container.setOnClickListener(v -> closeChatOverlay(act));

            LinearLayout root = new LinearLayout(act);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setClickable(true);
            root.setPadding(dp(act, 10), dp(act, 7), dp(act, 10), dp(act, 7));
            root.setBackground(box(0xEB0E1519, 0xCC567471, dp(act, 24), dp(act, 1)));

            // Live scroll buttons ▲ ▼ — ImGui chat updates immediately behind the bar!
            Button upBtn = new Button(act);
            upBtn.setText("▲");
            upBtn.setTextSize(13);
            upBtn.setTextColor(COL_TEXT);
            upBtn.setBackground(rippleBox(0xCC1B282E, 0x99587A7B, dp(act, 16), dp(act, 1)));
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
            dnBtn.setTextColor(COL_TEXT);
            dnBtn.setBackground(rippleBox(0xCC1B282E, 0x99587A7B, dp(act, 16), dp(act, 1)));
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
            input.setTextColor(0xFFEEF5F3);
            input.setHintTextColor(0xFF7B9391);
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            input.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            input.setBackground(box(0xCC090E11, 0x883F585A, dp(act, 18), dp(act, 1)));
            input.setPadding(dp(act, 15), dp(act, 8), dp(act, 15), dp(act, 8));
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.f);
            ip.setMargins(0, 0, dp(act, 8), 0);
            root.addView(input, ip);

            Button sendBtn = new Button(act);
            sendBtn.setText("➤");
            sendBtn.setAllCaps(false);
            sendBtn.setTextSize(16);
            sendBtn.setTypeface(font(act, true));
            sendBtn.setTextColor(0xFFF3F8F6);
            sendBtn.setBackground(rippleBox(COL_ACCENT, COL_ACCENT_S, dp(act, 18), dp(act, 1)));
            sendBtn.setPadding(dp(act, 16), dp(act, 7), dp(act, 16), dp(act, 7));
            sendBtn.setMinWidth(0); sendBtn.setMinimumWidth(0);
            sendBtn.setMinHeight(0); sendBtn.setMinimumHeight(0);
            pressAnim(sendBtn);
            root.addView(sendBtn, new LinearLayout.LayoutParams(-2, -2));

            Button closeBtn = new Button(act);
            closeBtn.setText("✕");
            closeBtn.setTextSize(13);
            closeBtn.setTextColor(COL_MUTED);
            closeBtn.setBackground(rippleBox(0xAA192429, 0x774A6466, dp(act, 16), dp(act, 1)));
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

            // Position capsule dynamically right above the soft keyboard (IME) so arrows & input are always visible
            final FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
            );
            final int sideMargin = dp(act, 16);
            final int gapAboveKb = dp(act, 8);
            barLp.setMargins(sideMargin, dp(act, 8), sideMargin, dp(act, 16));
            container.addView(root, barLp);

            final Runnable updateBarPosition = () -> {
                try {
                    int totalH = decor.getHeight();
                    if (totalH <= 0) return;
                    int imeBottom = 0;
                    if (Build.VERSION.SDK_INT >= 30) {
                        WindowInsets wi = decor.getRootWindowInsets();
                        if (wi != null) {
                            imeBottom = wi.getInsets(WindowInsets.Type.ime()).bottom;
                        }
                    }
                    if (imeBottom <= 0) {
                        Rect r = new Rect();
                        decor.getWindowVisibleDisplayFrame(r);
                        int diff = totalH - r.bottom;
                        if (diff > totalH / 6) {
                            imeBottom = diff;
                        }
                    }
                    int barH = root.getHeight() > 0 ? root.getHeight() : dp(act, 52);
                    int maxBottom = Math.max(dp(act, 12), totalH - barH - dp(act, 12));
                    int targetBottom = imeBottom > 0 ? Math.min(maxBottom, imeBottom + gapAboveKb) : dp(act, 18);
                    if (barLp.bottomMargin != targetBottom) {
                        barLp.bottomMargin = targetBottom;
                        root.setLayoutParams(barLp);
                    }
                } catch (Exception ignored) {}
            };

            ViewTreeObserver.OnGlobalLayoutListener gl = updateBarPosition::run;
            chatLayoutListener = gl;
            decor.getViewTreeObserver().addOnGlobalLayoutListener(gl);
            if (Build.VERSION.SDK_INT >= 20) {
                container.setOnApplyWindowInsetsListener((v, insets) -> {
                    updateBarPosition.run();
                    return insets;
                });
            }

            chatOverlayView = container;
            decor.addView(container, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ));

            input.post(() -> {
                input.requestFocus();
                try {
                    InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
                } catch (Exception ignored) {}
                root.postDelayed(updateBarPosition, 120);
                root.postDelayed(updateBarPosition, 320);
            });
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
                            row.setBackground(rippleBox(COL_CARD, 0x88445E5E, dp(act, 12), dp(act, 1)));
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
                                rs.setTextColor(0xFF7FA898);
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
                btnCancel.setBackground(rippleBox(0xFF1F2B30, 0xFF475F63, dp(act, 10), dp(act, 1)));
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
            retry.setBackground(rippleBox(0xFF233238, 0xFF567275, dp(act, 10), dp(act, 1)));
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
            exit.setBackground(rippleBox(0xFF6B3C3A, 0xFF9C5D5A, dp(act, 10), dp(act, 1)));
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

    private static void writeMobileIni(Activity act, String key, int val) {
        writeIniKeyToFile(activeIniFile(act), "MOBILE", key, val);
        try { nativeSetMobileSetting(key, val); } catch (Throwable ignored) {}
    }

    private static void writeIniKeyToFile(File f, String section, String key, int val) {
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

    private static void showInGameSettings(final Activity act) {
        final int rawRes = readMobileIni(act, "resolution", 50);
        final int res  = (rawRes == 25 || rawRes == 50 || rawRes == 75 || rawRes == 100) ? rawRes : 50;
        final int sh   = sanitizeShadow(readMobileIni(act, "shadows", 256));
        final int rawFps = readMobileIni(act, "fps", 30);
        final int fps  = (rawFps == 30 || rawFps == 45 || rawFps == 60) ? rawFps : 30;
        final int rawBtn = readMobileIni(act, "buttons", 120);
        final int btn  = (rawBtn >= 60 && rawBtn <= 140) ? rawBtn : 120;
        final int rawOpa = readMobileIni(act, "opacity", 100);
        final int opa  = (rawOpa >= 20 && rawOpa <= 100) ? rawOpa : 100;
        final int rawSens = readMobileIni(act, "sensitivity", 100);
        final int sens = (rawSens >= 60 && rawSens <= 180) ? rawSens : 100;
        final int vib  = readMobileIni(act, "vibration", 1);
        final int rawCsz = readMobileIni(act, "chatsize", 100);
        final int csz  = (rawCsz >= 70 && rawCsz <= 150) ? rawCsz : 100;
        final String[] items = {
            "3D-разрешение: " + res + "%",
            "Тени: " + shadowLabel(sh),
            "Лимит FPS: " + fps,
            "Размер кнопок: " + btn + "%",
            "Прозрачность кнопок: " + opa + "%",
            "Чувствительность: " + sens + "%",
            "Вибрация: " + (vib != 0 ? "Вкл" : "Выкл"),
            "Размер шрифта чата: " + csz + "%"
        };
        new AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Настройки Rather (применяются сразу)")
                .setItems(items, (d, which) -> {
                    if (which == 0) writeMobileIni(act, "resolution", res == 25 ? 50 : res == 50 ? 75 : res == 75 ? 100 : 25);
                    else if (which == 1) writeMobileIni(act, "shadows", nextShadow(sh));
                    else if (which == 2) writeMobileIni(act, "fps", fps == 30 ? 45 : fps == 45 ? 60 : 30);
                    else if (which == 3) writeMobileIni(act, "buttons", btn < 80 ? 80 : btn < 100 ? 100 : btn < 120 ? 120 : btn < 140 ? 140 : 60);
                    else if (which == 4) writeMobileIni(act, "opacity", opa < 50 ? 50 : opa < 75 ? 75 : opa < 100 ? 100 : 30);
                    else if (which == 5) writeMobileIni(act, "sensitivity", sens >= 180 ? 60 : sens + 20);
                    else if (which == 6) writeMobileIni(act, "vibration", vib != 0 ? 0 : 1);
                    else if (which == 7) {
                        int nextCsz = csz >= 150 ? 70 : csz + 10;
                        writeMobileIni(act, "chatsize", nextCsz);
                        nativeOnChatSizeChanged(nextCsz);
                    }
                    showInGameSettings(act);
                })
                .setNegativeButton("Назад", (d, w) -> {
                    pauseDialogOpen = false;
                    showPauseMenu();
                })
                .setOnCancelListener(d -> {
                    pauseDialogOpen = false;
                    SystemUi.hideBars(act);
                })
                .show();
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
            root.setPadding(dp(act, 22), dp(act, 18), dp(act, 22), dp(act, 18));
            root.setBackground(box(COL_BG, COL_STROKE, dp(act, 18), dp(act, 1)));

            TextView tvTitle = new TextView(act);
            tvTitle.setText("Rather RP");
            tvTitle.setTextSize(19);
            tvTitle.setTypeface(font(act, true));
            tvTitle.setTextColor(COL_TEXT);
            tvTitle.setGravity(Gravity.CENTER_HORIZONTAL);
            root.addView(tvTitle);

            String nick = getSavedNick();
            TextView tvSub = new TextView(act);
            tvSub.setText(nick.isEmpty() ? "Меню паузы" : ("Персонаж: " + nick));
            tvSub.setTextSize(12.5f);
            tvSub.setTextColor(COL_MUTED);
            tvSub.setGravity(Gravity.CENTER_HORIZONTAL);
            tvSub.setPadding(0, dp(act, 4), 0, dp(act, 14));
            root.addView(tvSub);

            final AlertDialog dlg = new AlertDialog.Builder(act)
                    .setView(root)
                    .setCancelable(true)
                    .create();

            final Runnable[] actions = {
                () -> { dlg.dismiss(); },
                () -> { dlg.dismiss(); showInGameSettings(act); },
                () -> { dlg.dismiss(); nativeOnOpenOriginalOptions(); },
                () -> { dlg.dismiss(); nativeOnReconnect(); },
                () -> { dlg.dismiss(); act.finish(); }
            };
            final String[] labels = {"Продолжить", "Настройки Rather", "Настройки игры (оригинал)", "Переподключиться", "Выйти в лаунчер"};
            final int[] fills   = {COL_ACCENT, COL_CARD, 0xFF1F2B30, 0xFF233238, 0xFF6B3C3A};
            final int[] strokes = {COL_ACCENT_S, COL_STROKE, 0xFF5A7578, 0xFF567275, 0xFF9C5D5A};

            for (int i = 0; i < labels.length; ++i) {
                final int idx = i;
                Button b = new Button(act);
                b.setText(labels[i]);
                b.setAllCaps(false);
                b.setTextSize(14.5f);
                b.setTypeface(font(act, i == 0 || i == 4));
                b.setTextColor(COL_TEXT);
                b.setBackground(rippleBox(fills[i], strokes[i], dp(act, 11), dp(act, 1)));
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
