package com.clonebox.app;

import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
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
    private final ImageView find;
    private final TextView title;

    HomeView(MainActivity a, List<CloneRecord> records) {
        super(a); host = a; ui = new Ui(a);
        all = records; visible.addAll(records);
        setOrientation(VERTICAL);
        setBackgroundColor(Color.WHITE);
        a.getWindow().setStatusBarColor(Color.WHITE);

        LinearLayout toolbar = ui.stack(false);
        toolbar.setPaddingRelative(ui.dp(20), 0, ui.dp(8), 0);
        title = ui.label("我的应用", 21, INK, true);
        title.setAccessibilityHeading(true);
        title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        toolbar.addView(title, ui.weight());
        search = new EditText(a); search.setSingleLine(); search.setHint("搜索分身名称或地址");
        search.setTextSize(15); search.setVisibility(GONE);
        search.setBackground(ui.bg(0xfff3f6fa, 14)); ui.pad(search, 12, 0);
        search.setFilters(new InputFilter[]{new InputFilter.LengthFilter(128)});
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener((view,action,event)->{
            if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) return false;
            a.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(),0);
            search.clearFocus(); return true;
        });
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
        toolbar.addView(search, new LinearLayout.LayoutParams(0, ui.dp(44), 1));
        find = ui.icon(R.drawable.ui_search, MUTED, "搜索分身");
        ui.pad(find,12,12);
        ui.press(find,0,24, () -> {
            if (closeSearch()) return;
            find.setImageResource(R.drawable.ui_search_close);
            find.setContentDescription("关闭搜索");
            title.setVisibility(GONE); search.setVisibility(VISIBLE); search.requestFocus();
            search.post(() -> a.getSystemService(InputMethodManager.class).showSoftInput(search, 0));
        });
        toolbar.addView(find,ui.dp(48),ui.dp(48)); addView(toolbar,MATCH_PARENT,ui.dp(60));

        grid = new GridView(a); grid.setNumColumns(3); grid.setVerticalSpacing(ui.dp(12)); grid.setHorizontalSpacing(ui.dp(12));
        grid.setPadding(ui.dp(20),ui.dp(4),ui.dp(20),ui.dp(20)); grid.setClipToPadding(false);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH); grid.setAdapter(adapter);
        addView(grid,ui.fill());
        View divider = new View(a); divider.setBackgroundColor(0xffedf0f4); addView(divider,MATCH_PARENT,ui.dp(1));
        LinearLayout nav = ui.stack(false);
        nav.setMinimumHeight(ui.dp(68));
        addView(nav, MATCH_PARENT, WRAP_CONTENT);
        navItem(nav, "多开", R.drawable.ui_home, () -> { closeSearch(); grid.smoothScrollToPosition(0); });
        navItem(nav, "位置保护", R.drawable.ui_pin, () -> { closeSearch(); host.map(null); });
        navItem(nav, "我的", R.drawable.ui_person, host::diagnostics);
    }
    boolean closeSearch() {
        if (search.getVisibility() != VISIBLE) return false;
        host.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0);
        find.setImageResource(R.drawable.ui_search);
        find.setContentDescription("搜索分身");
        search.setText(""); search.setVisibility(GONE); title.setVisibility(VISIBLE); return true;
    }
    private void navItem(LinearLayout bar, String title, int icon, Runnable action) {
        boolean active = icon == R.drawable.ui_home;
        boolean location = icon == R.drawable.ui_pin;
        int color = active ? BLUE : location ? INK : MUTED;
        LinearLayout tile = ui.stack(true);
        tile.setSelected(active);
        ui.pad(tile, 0, 7);
        ImageView symbol = ui.icon(icon, location ? Color.WHITE : color, null);
        ui.pad(symbol, 16, 4);
        if (active || location) symbol.setBackground(ui.bg(location ? BLUE : BLUE_TINT, 16));
        tile.addView(symbol, ui.dp(56), ui.dp(32));
        TextView label = ui.label(title, 12, color, active);
        label.setPadding(0, ui.dp(2), 0, 0);
        tile.addView(label, WRAP_CONTENT, WRAP_CONTENT);
        ui.press(tile,0,18,action); bar.addView(tile,ui.weight());
    }
    private class Tiles extends BaseAdapter {
        public int getCount() { return visible.size()+1; }
        public CloneRecord getItem(int i) { return i < visible.size() ? visible.get(i) : null; }
        public long getItemId(int i) { return i; }
        public View getView(int index, View reusable, ViewGroup parent) {
            CloneRecord c = getItem(index);
            FrameLayout tile = new FrameLayout(host);
            tile.setLayoutParams(new AbsListView.LayoutParams(MATCH_PARENT,ui.dp(160)));
            LinearLayout body = ui.stack(true);
            body.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            body.setPadding(ui.dp(5),ui.dp(34),ui.dp(5),ui.dp(4));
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
                // Keep a 48dp target while placing the smaller glyph above the app icon.
                gear.setPadding(ui.dp(22),ui.dp(8),ui.dp(8),ui.dp(22));
                ui.press(gear,0,22,()->host.details(c));
                tile.addView(gear,new FrameLayout.LayoutParams(ui.dp(48),ui.dp(48),Gravity.TOP | Gravity.END));
                ui.press(tile,0xfff5f8fc,14,()->host.launch(c));
                tile.setOnLongClickListener(v -> {host.details(c); return true;});
            }
            body.addView(logo,ui.dp(55),ui.dp(55));
            TextView name = ui.label(c == null ? "添加分身" : c.name,15,c==null?0xff758194:INK,false);
            name.setPadding(0,ui.dp(8),0,0); name.setSingleLine(); name.setEllipsize(TextUtils.TruncateAt.END);
            body.addView(name,MATCH_PARENT,WRAP_CONTENT);
            LinearLayout row = ui.stack(false); row.setPadding(0,ui.dp(6),0,0);
            if (c != null) {
                String subtitle = c.latitude == null ? "跟随系统" : c.address.isEmpty() ?
                    String.format(Locale.US,"%.3f, %.3f",c.latitude,c.longitude) : c.address;
                TextView address = ui.label(subtitle,11,BLUE,false);
                address.setSingleLine(); address.setEllipsize(TextUtils.TruncateAt.END);
                address.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                Drawable pin=host.getDrawable(R.drawable.ui_pin).mutate(); pin.setTint(BLUE);
                pin.setBounds(0,0,ui.dp(13),ui.dp(13));
                address.setCompoundDrawablesRelative(pin,null,null,null);
                address.setCompoundDrawablePadding(ui.dp(3));
                // Wrap the icon and text together; the row bounds still constrain long addresses.
                row.addView(address,new LinearLayout.LayoutParams(WRAP_CONTENT,WRAP_CONTENT));
                row.setContentDescription("修改 "+c.name+" 的位置");
                ui.press(row,0,12,()->host.map(c));
            }
            body.addView(row, MATCH_PARENT, ui.dp(36));
            return tile;
        }
    }
}
