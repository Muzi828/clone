package com.clonebox.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The saved credential never enters the view hierarchy or instance state. */
final class MapKeyView {
    private static final ExecutorService SAVER = Executors.newSingleThreadExecutor();

    static void bind(Activity activity, LinearLayout card, Runnable done) {
        Ui ui = new Ui(activity);
        MapSettings settings = new MapSettings(activity);
        boolean saved = !settings.key().isEmpty();
        LinearLayout header = ui.stack(false);
        header.addView(ui.icon(R.drawable.ui_pin, Ui.BLUE, null), ui.dp(22), ui.dp(22));
        TextView title = ui.label("高德地图", 17, Ui.INK, true);
        title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        ui.pad(title, 8, 0);
        header.addView(title, ui.weight());
        TextView status = ui.label(saved ? "已配置" : "未配置", 12,
                saved ? 0xff13764e : Ui.MUTED, false);
        status.setBackground(ui.bg(saved ? 0xffe7f7ef : 0xfff1f4f8, 14));
        ui.pad(status, 11, 5);
        header.addView(status);
        card.addView(header, -1, ui.dp(34));

        TextView label = ui.label("Web 服务 Key", 14, Ui.MUTED, false);
        label.setGravity(Gravity.START | Gravity.BOTTOM);
        card.addView(label, -1, ui.dp(42));
        EditText key = new EditText(activity);
        key.setSingleLine();
        key.setTextSize(16);
        key.setTextColor(Ui.INK);
        key.setHintTextColor(0xff7a8598);
        key.setBackground(ui.bg(0xfff3f6fa, 14));
        ui.pad(key, 15, 0);
        key.setHint(saved ? "••••   ••••   ••••   ••••" : "输入高德密钥");
        key.setContentDescription("高德 Web 服务 Key");
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        key.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        key.setSaveEnabled(false);
        key.setSaveFromParentEnabled(false);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        key.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        key.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_DONE);
        LinearLayout.LayoutParams field = new LinearLayout.LayoutParams(-1, ui.dp(52));
        field.setMargins(0, ui.dp(10), 0, ui.dp(22));
        card.addView(key, field);

        TextView save = ui.label("保存", 16, Color.WHITE, true);
        TextView clear = ui.label("清除密钥", 14, 0xffc7333a, false);
        Runnable finish = () -> {
            key.setText("");
            activity.getSystemService(InputMethodManager.class)
                    .hideSoftInputFromWindow(key.getWindowToken(), 0);
            done.run();
        };
        ui.press(save, Ui.BLUE, 24, () -> {
            String entered = key.getText().toString().trim();
            if (saved && entered.isEmpty()) { finish.run(); return; }
            if (!entered.matches("[A-Fa-f0-9]{32}")) {
                key.setError("请输入 32 位高德 Web 服务 Key");
                key.requestFocus();
                return;
            }
            key.setText("");
            key.setEnabled(false);
            save.setEnabled(false);
            clear.setEnabled(false);
            save.setText("保存中…");
            SAVER.execute(() -> {
                try {
                    settings.save(entered);
                    activity.runOnUiThread(() -> {
                        if (card.isAttachedToWindow() && !activity.isFinishing()) finish.run();
                    });
                } catch (Exception error) {
                    activity.runOnUiThread(() -> {
                        if (!card.isAttachedToWindow() || activity.isFinishing()) return;
                        save.setEnabled(true);
                        save.setText("保存");
                        clear.setEnabled(true);
                        key.setEnabled(true);
                        key.setError("保存失败，请重试");
                    });
                }
            });
        });
        key.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            if (save.isEnabled()) save.performClick();
            return true;
        });
        card.addView(save, -1, ui.dp(48));
        if (settings.configured()) {
            ui.press(clear, 0, 14, () -> new AlertDialog.Builder(activity)
                    .setTitle("清除高德密钥？").setNegativeButton("取消", null)
                    .setPositiveButton("清除", (dialog, which) -> {
                        settings.clear();
                        finish.run();
                    }).show());
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, ui.dp(48));
            params.topMargin = ui.dp(6);
            card.addView(clear, params);
        }
    }
}
