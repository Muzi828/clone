package com.clonebox.app;

import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.*;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.util.*;
import static android.view.ViewGroup.LayoutParams.*;
import static com.clonebox.app.Ui.*;

final class HomeView extends LinearLayout {
    private final MainActivity host;
    private final Ui ui;
    private final List<CloneRecord> all, visible = new ArrayList<>();
    private final GridView grid;
    private final Tiles adapter = new Tiles();
    private final EditText search;
    private final TextView title;

    HomeView(MainActivity a, List<CloneRecord> records) {
        super(a); host = a; ui = new Ui(a);
        all = records; visible.addAll(records);
        setOrientation(VERTICAL);
        setBackgroundColor(0xffebf2f9);
        a.getWindow().setStatusBarColor(0xffffe7a5);
        LinearLayout tools = ui.stack(false);
        shortcut(tools, "位置保护", R.drawable.ui_pin, 0xff46c88b, () -> host.map(null));
        shortcut(tools, "权限设置", R.drawable.ui_lock, 0xff5287fb, host::permissions);
        addView(tools, MATCH_PARENT, ui.dp(getResources().getConfiguration().screenHeightDp < 540 ? 88 : 114));

        LinearLayout panel = ui.stack(true);
        GradientDrawable bg = ui.bg(Color.WHITE, 20);
        float r = ui.dp(22);
        bg.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});
        panel.setBackground(bg);
        addView(panel, ui.fill());
        LinearLayout toolbar = ui.stack(false); ui.pad(toolbar, 16, 0);
        title = ui.label("我的应用", 17, INK, true);
        title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL); ui.pad(title, 6, 0);
        toolbar.addView(title, ui.weight());
        search = new EditText(a); search.setSingleLine(); search.setHint("搜索分身名称或地址");
        search.setTextSize(15); search.setVisibility(GONE);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void afterTextChanged(Editable s) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                String q = s.toString().trim().toLowerCase(Locale.ROOT);
                visible.clear();
                for (CloneRecord c : all)
                    if ((c.name+" "+c.address+" "+c.packageName).toLowerCase(Locale.ROOT).contains(q)) visible.add(c);
                adapter.notifyDataSetChanged();
                grid.setSelection(0);
            }
        });
        toolbar.addView(search, ui.weight());
        ImageView find = ui.icon(R.drawable.ui_search, 0xff778295, "搜索分身");
        ui.pad(find,12,12);
        ui.press(find,0,24, () -> {
            if (closeSearch()) return;
            title.setVisibility(GONE); search.setVisibility(VISIBLE); search.requestFocus();
            search.post(() -> a.getSystemService(InputMethodManager.class).showSoftInput(search, 0));
        });
        toolbar.addView(find,ui.dp(48),ui.dp(48)); panel.addView(toolbar,MATCH_PARENT,ui.dp(60));

        grid = new GridView(a); grid.setNumColumns(3); grid.setVerticalSpacing(ui.dp(12)); grid.setHorizontalSpacing(ui.dp(12));
        grid.setPadding(ui.dp(20),ui.dp(4),ui.dp(20),ui.dp(20)); grid.setClipToPadding(false);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH); grid.setAdapter(adapter);
        panel.addView(grid,ui.fill());
        View divider = new View(a); divider.setBackgroundColor(0xffedf0f4); addView(divider,MATCH_PARENT,ui.dp(1));
        LinearLayout nav = ui.stack(false); nav.setBackgroundColor(Color.WHITE);
        addView(nav, MATCH_PARENT, ui.dp(70));
        navItem(nav, "多开", R.drawable.ui_home, () -> { closeSearch(); grid.smoothScrollToPosition(0); });
        navItem(nav, "教程", R.drawable.ui_book, host::guide);
        LinearLayout add = ui.stack(true);
        ImageView plus = ui.icon(R.drawable.ui_plus, INK, "新建分身"); ui.pad(plus,8,8);
        ui.press(plus,YELLOW,24,host::chooseApp);
        add.addView(plus,ui.dp(58),ui.dp(44)); nav.addView(add,ui.weight());
        navItem(nav, "相册", R.drawable.ui_photo, host::albums);
        navItem(nav, "我的", R.drawable.ui_person, host::diagnostics);
    }
    boolean closeSearch() {
        if (search.getVisibility() != VISIBLE) return false;
        host.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.setText(""); search.setVisibility(GONE); title.setVisibility(VISIBLE); return true;
    }
    private void shortcut(LinearLayout bar, String title, int icon, int color, Runnable action) {
        LinearLayout tile = ui.stack(true);
        ImageView symbol = ui.icon(icon,Color.WHITE,null); symbol.setBackground(ui.bg(color,30)); ui.pad(symbol,10,10);
        tile.addView(symbol,ui.dp(46),ui.dp(46));
        TextView name = ui.label(title,15,INK,false); name.setPadding(0,ui.dp(9),0,0); tile.addView(name);
        ui.press(tile,0,20,action); bar.addView(tile,ui.weight());
    }
    private void navItem(LinearLayout bar, String title, int icon, Runnable action) {
        int color = bar.getChildCount() == 0 ? 0xff101215 : 0xff838b9a;
        LinearLayout tile = ui.stack(true);
        tile.addView(ui.icon(icon,color,null),ui.dp(23),ui.dp(23));
        TextView label = ui.label(title,12,color,false); label.setPadding(0,ui.dp(3),0,0); tile.addView(label);
        ui.press(tile,0,18,action); bar.addView(tile,ui.weight());
    }
    private class Tiles extends BaseAdapter {
        public int getCount() { return visible.size()+1; }
        public CloneRecord getItem(int i) { return i < visible.size() ? visible.get(i) : null; }
        public long getItemId(int i) { return i; }
        public View getView(int index, View reusable, ViewGroup parent) {
            CloneRecord c = getItem(index);
            FrameLayout tile = new FrameLayout(host);
            tile.setLayoutParams(new AbsListView.LayoutParams(MATCH_PARENT,ui.dp(164)));
            LinearLayout body = ui.stack(true);
            body.setPadding(ui.dp(5),ui.dp(28),ui.dp(5),0);
            tile.addView(body, MATCH_PARENT, MATCH_PARENT);
            FrameLayout logo = new FrameLayout(host);
            ImageView icon = new ImageView(host);
            logo.addView(icon,MATCH_PARENT,MATCH_PARENT);
            if (c == null) {
                icon.setImageResource(R.drawable.ui_add); icon.setColorFilter(0xff929da9);
                ui.press(tile,0xfff5f8fc,14,host::chooseApp);
            } else {
                PackageManager pm = host.getPackageManager();
                try { icon.setImageDrawable(pm.getApplicationIcon(c.packageName)); }
                catch (Exception missing) { icon.setImageDrawable(pm.getDefaultActivityIcon()); }
                TextView number = ui.label(String.valueOf(c.userId),10,Color.WHITE,true);
                number.setBackground(ui.bg(0xee191c22,6)); ui.pad(number,5,0);
                logo.addView(number,new FrameLayout.LayoutParams(WRAP_CONTENT,ui.dp(16),Gravity.BOTTOM | Gravity.START));
                ImageView gear = ui.icon(R.drawable.ui_gear,0xff8b96a8,"管理 "+c.name);
                ui.pad(gear,12,12); ui.press(gear,0,22,()->host.details(c));
                tile.addView(gear,new FrameLayout.LayoutParams(ui.dp(42),ui.dp(42),Gravity.TOP | Gravity.END));
                ui.press(tile,0xfff5f8fc,14,()->host.launch(c));
                tile.setOnLongClickListener(v -> {host.details(c); return true;});
            }
            body.addView(logo,ui.dp(55),ui.dp(55));
            TextView name = ui.label(c == null ? "添加分身" : c.name,15,c==null?0xff758194:INK,false);
            name.setPadding(0,ui.dp(8),0,0); name.setSingleLine(); name.setEllipsize(TextUtils.TruncateAt.END);
            body.addView(name,MATCH_PARENT,WRAP_CONTENT);
            LinearLayout row = ui.stack(false); row.setPadding(0,ui.dp(6),0,0);
            if (c != null) {
                row.addView(ui.icon(R.drawable.ui_pin, BLUE, null),ui.dp(13),ui.dp(13));
                String subtitle = c.latitude == null ? "设置位置" : c.address.isEmpty() ?
                    String.format(Locale.US,"%.4f, %.4f",c.latitude,c.longitude) : c.address;
                TextView address = ui.label(subtitle,11,BLUE,false);
                address.setSingleLine(); address.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(address,WRAP_CONTENT,WRAP_CONTENT);
                row.setOnClickListener(v -> host.map(c));
            }
            body.addView(row, MATCH_PARENT, ui.dp(28));
            return tile;
        }
    }
}
