package com.clonebox.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.List;
import java.util.function.IntConsumer;
import static android.view.ViewGroup.LayoutParams.*;

final class AddressDialogs {
    private static Dialog popup(Ui ui, View body, int width) {
        Dialog dialog = new Dialog(ui.context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(.32f);
        if ((ui.context.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0)
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setContentView(body);
        int available = ui.context.getWindowManager().getCurrentWindowMetrics().getBounds().width();
        window.setLayout(Math.min(ui.dp(width), available - ui.dp(36)), WRAP_CONTENT);
        return dialog;
    }

    private static ImageView icon(Ui ui, CloneRecord record) {
        ImageView image = new ImageView(ui.context);
        PackageManager pm = ui.context.getPackageManager();
        try { image.setImageDrawable(pm.getApplicationIcon(record.packageName)); }
        catch (PackageManager.NameNotFoundException missing) { image.setImageDrawable(pm.getDefaultActivityIcon()); }
        image.setBackground(ui.bg(0xfff4f6fa, 10));
        image.setClipToOutline(true);
        return image;
    }

    private static TextView line(Ui ui, String value, int size, int color, boolean bold) {
        TextView text = ui.label(value, size, color, bold);
        text.setSingleLine();
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        return text;
    }

    static void choose(Activity activity, List<CloneRecord> records, String address, IntConsumer apply) {
        Ui ui = new Ui(activity);
        LinearLayout panel = ui.stack(true);
        panel.setBackground(ui.bg(0xfff4f6fa, 24));
        ui.pad(panel, 16, 16);
        Dialog dialog = popup(ui, panel, 390);
        LinearLayout header = ui.stack(false);
        header.addView(line(ui, "应用地址", 18, Ui.INK, true), ui.weight());
        ImageView close = ui.icon(R.drawable.ui_search_close, Ui.MUTED, "取消");
        ui.pad(close, 13, 13);
        ui.press(close, 0, 24, dialog::dismiss);
        header.addView(close, ui.dp(46), ui.dp(46));
        panel.addView(header, MATCH_PARENT, ui.dp(46));

        LinearLayout location = ui.stack(false);
        ImageView pin = ui.icon(R.drawable.ui_pin, Ui.BLUE, null);
        pin.setBackground(ui.bg(Ui.BLUE_TINT, 16));
        ui.pad(pin, 7, 7);
        location.addView(pin, ui.dp(32), ui.dp(32));
        TextView value = line(ui, address, 14, Ui.MUTED, false);
        ui.pad(value, 10, 0);
        location.addView(value, ui.weight());
        panel.addView(location, MATCH_PARENT, ui.dp(44));

        ListView list = new ListView(activity);
        list.setBackground(ui.bg(Color.WHITE, 18));
        list.setClipToOutline(true);
        list.setDivider(null);
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return records.size(); }
            @Override public CloneRecord getItem(int i) { return records.get(i); }
            @Override public long getItemId(int i) { return getItem(i).userId; }
            @Override public View getView(int i, View recycled, ViewGroup parent) {
                CloneRecord record = getItem(i);
                LinearLayout row = ui.stack(false);
                ui.pad(row, 14, 0);
                row.addView(icon(ui, record), ui.dp(38), ui.dp(38));
                TextView name = line(ui, record.name, 16, Ui.INK, false);
                ui.pad(name, 12, 0);
                row.addView(name, ui.weight());
                ImageView arrow = ui.icon(R.drawable.ui_back, 0xff9ca6b7, null);
                arrow.setRotation(180);
                row.addView(arrow, ui.dp(17), ui.dp(17));
                row.setLayoutParams(new ListView.LayoutParams(MATCH_PARENT, ui.dp(66)));
                return row;
            }
        });
        list.setOnItemClickListener((parent, row, index, id) -> {
            dialog.dismiss();
            apply.accept(records.get(index).userId);
        });
        int height = activity.getWindowManager().getCurrentWindowMetrics().getBounds().height();
        int limit = Math.min(height / 2, Math.max(ui.dp(66), height - ui.dp(216)));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(MATCH_PARENT,
                Math.min(limit, ui.dp(66) * records.size()));
        size.topMargin = ui.dp(14);
        panel.addView(list, size);
        dialog.show();
    }

    static Dialog progress(Activity activity, String title) {
        Ui ui = new Ui(activity);
        LinearLayout card = ui.stack(false);
        card.setBackground(ui.bg(Color.WHITE, 20));
        ui.pad(card, 20, 22);
        card.addView(new ProgressBar(activity), ui.dp(26), ui.dp(26));
        TextView message = ui.label(title, 16, Ui.INK, true);
        message.setPadding(ui.dp(14), 0, 0, 0);
        card.addView(message);
        Dialog dialog = popup(ui, card, 276);
        dialog.setCancelable(false);
        dialog.show();
        return dialog;
    }

    static void applied(Activity activity, CloneRecord record) {
        Ui ui = new Ui(activity);
        LinearLayout card = ui.stack(false);
        card.setBackground(ui.bg(Color.WHITE, 18));
        card.setElevation(ui.dp(8));
        card.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.pad(card, 16, 14);
        card.addView(icon(ui, record), ui.dp(40), ui.dp(40));
        LinearLayout labels = ui.stack(true);
        ui.pad(labels, 12, 0);
        labels.addView(line(ui, "地址已保存到卡片", 16, Ui.INK, true), MATCH_PARENT, WRAP_CONTENT);
        labels.addView(line(ui, record.name, 13, Ui.MUTED, false), MATCH_PARENT, WRAP_CONTENT);
        card.addView(labels, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        TextView tick = ui.label("✓", 17, Color.WHITE, true);
        tick.setBackground(ui.bg(Ui.BLUE, 16));
        tick.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        card.addView(tick, ui.dp(32), ui.dp(32));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM);
        params.setMargins(ui.dp(20), 0, ui.dp(20), ui.dp(84));
        activity.addContentView(card, params);
        card.setTranslationY(ui.dp(10));
        card.setAlpha(0);
        card.animate().alpha(1).translationY(0).setDuration(160).start();
        card.postDelayed(() -> card.animate().alpha(0).setDuration(180).withEndAction(() -> {
            if (card.getParent() instanceof ViewGroup) ((ViewGroup) card.getParent()).removeView(card);
        }).start(), 1600);
    }
}
