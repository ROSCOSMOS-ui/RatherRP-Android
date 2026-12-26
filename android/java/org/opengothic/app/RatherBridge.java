package org.opengothic.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/** Native Android chat keyboard & kick/error dialog for Rather RP. */
public final class RatherBridge {
    private static volatile WeakReference<Activity> activityRef = new WeakReference<>(null);
    private static volatile boolean chatDialogOpen = false;
    private static volatile boolean kickDialogOpen = false;

    private RatherBridge() {}

    static void init(Activity activity) {
        activityRef = new WeakReference<>(activity);
        chatDialogOpen = false;
        kickDialogOpen = false;
    }

    private static native void nativeOnChatSend(String text);

    private static GradientDrawable box(int fill, int stroke, int rad) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setStroke(2, stroke);
        d.setCornerRadius(rad);
        return d;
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
            LinearLayout root = new LinearLayout(act);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setPadding(24, 18, 24, 18);
            root.setBackground(box(0xEE141B1F, 0xFF56706E, 18));

            final EditText input = new EditText(act);
            input.setSingleLine(true);
            input.setHint("Написать в чат...");
            input.setTextColor(0xFFDCE5E3);
            input.setHintTextColor(0xFF7D9190);
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            input.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            input.setBackground(box(0xAA0C1114, 0xFF425958, 12));
            input.setPadding(24, 16, 24, 16);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.f);
            ip.setMargins(0, 0, 16, 0);
            root.addView(input, ip);

            Button sendBtn = new Button(act);
            sendBtn.setText("Отпр.");
            sendBtn.setAllCaps(false);
            sendBtn.setTextColor(0xFFE8F0EE);
            sendBtn.setTypeface(Typeface.DEFAULT_BOLD);
            sendBtn.setBackground(box(0xFF47665E, 0xFF7FA39A, 12));
            sendBtn.setPadding(28, 12, 28, 12);
            root.addView(sendBtn);

            final AlertDialog dlg = new AlertDialog.Builder(act)
                    .setView(root)
                    .setCancelable(true)
                    .create();

            final Runnable submit = () -> {
                String msg = input.getText().toString().trim();
                dlg.dismiss();
                if (!msg.isEmpty())
                    nativeOnChatSend(msg);
            };

            sendBtn.setOnClickListener(v -> submit.run());
            input.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                    submit.run();
                    return true;
                }
                return false;
            });

            dlg.setOnDismissListener(d -> {
                chatDialogOpen = false;
                InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null)
                    imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
                SystemUi.hideBars(act);
            });

            if (dlg.getWindow() != null) {
                dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
                dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            }
            dlg.show();
            input.requestFocus();
            input.postDelayed(() -> {
                InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null)
                    imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            }, 80);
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
            boxLayout.setPadding(36, 30, 36, 26);
            boxLayout.setBackground(box(0xF2141B1F, 0xFF56706E, 22));

            TextView tvTitle = new TextView(act);
            tvTitle.setText(title == null || title.isEmpty() ? "Нет соединения" : title);
            tvTitle.setTextSize(19);
            tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
            tvTitle.setTextColor(0xFFDCE5E3);
            boxLayout.addView(tvTitle);

            TextView tvMsg = new TextView(act);
            tvMsg.setText(message == null || message.isEmpty() ? "Сервер недоступен или нет подключения к интернету." : message);
            tvMsg.setTextSize(14);
            tvMsg.setTextColor(0xFFA0B3B1);
            tvMsg.setPadding(0, 14, 0, 26);
            boxLayout.addView(tvMsg);

            LinearLayout btns = new LinearLayout(act);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            btns.setGravity(Gravity.END);

            Button retry = new Button(act);
            retry.setText("Повторить");
            retry.setAllCaps(false);
            retry.setTextColor(0xFFDCE5E3);
            retry.setBackground(box(0xFF28373C, 0xFF5A7378, 12));
            retry.setPadding(26, 12, 26, 12);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rp.setMargins(0, 0, 14, 0);
            btns.addView(retry, rp);

            Button exit = new Button(act);
            exit.setText("Выйти в лаунчер");
            exit.setAllCaps(false);
            exit.setTextColor(0xFFF0E8E8);
            exit.setTypeface(Typeface.DEFAULT_BOLD);
            exit.setBackground(box(0xFF6B3C3A, 0xFF9C5D5A, 12));
            exit.setPadding(26, 12, 26, 12);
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
}
