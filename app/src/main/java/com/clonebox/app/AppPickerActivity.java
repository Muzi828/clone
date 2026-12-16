package com.clonebox.app;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Explicitly opted-in, local launcher-app selection. It never installs or launches the chosen app. */
public final class AppPickerActivity extends Activity {
    public static final String EXTRA_PACKAGE = "package";
    private static final int INK = 0xff202125, MUTED = 0xff7b8190, BLUE = 0xff4269d0;
    private static final int CARD = 0xfff3f5f9, YELLOW = 0xffffe9a8;
    private final ExecutorService scanner = Executors.newSingleThreadExecutor();
    private final ExecutorService iconWorker = Executors.newFixedThreadPool(2);
    private final List<AppEntry> installed = new ArrayList<>(), visible = new ArrayList<>();
    private final Set<String> pendingIcons = new HashSet<>();
    private final LruCache<String, Bitmap> icons = new LruCache<String, Bitmap>(6 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getByteCount(); }
    };
    private Future<?> scanTask;
    private LinearLayout body, statePanel;
    private FrameLayout resultArea;
    private TextView count;
    private EditText search;
    private ListView list;
    private AppAdapter adapter;
    private String query = "";
    private boolean includeUpdated, screenEnabled, firstResume = true, fromSettings, loading, selected;
    private int generation;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setResult(RESULT_CANCELED);
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0)
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(Color.WHITE);
        getWindow().setNavigationBarColor(Color.WHITE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (state != null) {
            query = state.getString("query", ""); includeUpdated = state.getBoolean("include_updated");
        }
        buildScreen(AppAccess.isEnabled(this));
    }

    @Override protected void onResume() {
        super.onResume();
        boolean enabled = AppAccess.isEnabled(this);
        if (enabled != screenEnabled) buildScreen(enabled);
        if (enabled && (firstResume || fromSettings || installed.isEmpty())) refresh();
        firstResume = false; fromSettings = false;
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("query", query); out.putBoolean("include_updated", includeUpdated);
        super.onSaveInstanceState(out);
    }

    @Override protected void onDestroy() {
        generation++;
        if (scanTask != null) scanTask.cancel(true);
        scanner.shutdownNow(); iconWorker.shutdownNow(); icons.evictAll();
        super.onDestroy();
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private GradientDrawable background(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable(); drawable.setColor(color); drawable.setCornerRadius(dp(radius)); return drawable;
    }
    private LinearLayout column() { LinearLayout view = new LinearLayout(this); view.setOrientation(LinearLayout.VERTICAL); return view; }
    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this); view.setText(value); view.setTextSize(size); view.setTextColor(color);
        view.setLineSpacing(dp(3), 1); if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); return view;
    }
    private void gap(LinearLayout parent, int height) { parent.addView(new View(this), new LinearLayout.LayoutParams(1, dp(height))); }
    private TextView link(String title, Runnable action) {
        TextView view = text(title, 14, BLUE, false); view.setGravity(Gravity.CENTER); view.setMinHeight(dp(48));
        view.setPadding(dp(8), 0, dp(8), 0); view.setOnClickListener(clicked -> action.run()); return view;
    }
    private Button primary(String label, Runnable action) {
        Button button = new Button(this); button.setText(label); button.setAllCaps(false); button.setTextSize(16);
        button.setTextColor(INK); button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setBackground(background(YELLOW, 16)); button.setMinHeight(dp(52));
        button.setOnClickListener(clicked -> action.run()); return button;
    }

    private void buildScreen(boolean enabled) {
        screenEnabled = enabled;
        if (!enabled) {
            generation++; loading = false; installed.clear(); visible.clear(); pendingIcons.clear(); icons.evictAll();
            if (scanTask != null) scanTask.cancel(true);
        }
        LinearLayout root = column(); root.setBackgroundColor(Color.WHITE); root.setPadding(dp(20), dp(4), dp(20), dp(12));
        LinearLayout toolbar = new LinearLayout(this); toolbar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text("‹", 36, INK, false); back.setGravity(Gravity.CENTER); back.setContentDescription("返回");
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(44), dp(52))); back.setOnClickListener(view -> finish());
        toolbar.addView(text("选择应用", 20, INK, true), new LinearLayout.LayoutParams(0, -2, 1));
        TextView refresh = link("刷新", this::refresh); refresh.setVisibility(enabled ? View.VISIBLE : View.INVISIBLE); toolbar.addView(refresh);
        root.addView(toolbar);
        body = column();
        setContentView(root);
        if (!enabled) {
            ScrollView scroll = new ScrollView(this); scroll.addView(body);
            root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            gap(body, 14); body.addView(text("给常用应用一个新空间", 25, INK, true)); gap(body, 7);
            body.addView(text("选择手机中已安装的应用，创建独立分身", 13, MUTED, false)); gap(body, 22);
            showAccessCard(); return;
        }
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout searchBox = new LinearLayout(this); searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(dp(14), 0, dp(8), 0); searchBox.setBackground(background(CARD, 15));
        searchBox.addView(new SearchGlyph(), new LinearLayout.LayoutParams(dp(23), dp(23)));
        search = new EditText(this); search.setTextSize(15); search.setSingleLine(); search.setHint("搜索应用名称或包名");
        search.setHintTextColor(MUTED); search.setTextColor(INK); search.setBackgroundColor(Color.TRANSPARENT);
        search.setPadding(dp(10), 0, 0, 0); search.setImeOptions(EditorInfo.IME_ACTION_SEARCH); search.setText(query);
        searchBox.addView(search, new LinearLayout.LayoutParams(0, dp(52), 1));
        TextView clear = link("清除", () -> search.setText("")); clear.setContentDescription("清除搜索"); searchBox.addView(clear);
        body.addView(searchBox);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { query = s.toString(); if (!loading) filter(); }
            @Override public void afterTextChanged(Editable editable) { }
        });
        Switch systemApps = new Switch(this); systemApps.setText("包含已更新的系统应用"); systemApps.setTextSize(13);
        systemApps.setTextColor(MUTED); systemApps.setMinHeight(dp(48)); systemApps.setChecked(includeUpdated);
        systemApps.setOnCheckedChangeListener((button, checked) -> { includeUpdated = checked; if (!loading) filter(); }); body.addView(systemApps);
        count = text("", 12, MUTED, false); count.setPadding(0, dp(2), 0, dp(12)); body.addView(count);
        resultArea = new FrameLayout(this); body.addView(resultArea, new LinearLayout.LayoutParams(-1, 0, 1));
        list = new ListView(this); list.setDivider(null); list.setSelector(android.R.color.transparent); list.setClipToPadding(false);
        adapter = new AppAdapter(); list.setAdapter(adapter); resultArea.addView(list, new FrameLayout.LayoutParams(-1, -1));
        statePanel = column(); statePanel.setPadding(dp(20), dp(28), dp(20), dp(24)); statePanel.setBackground(background(CARD, 20));
        resultArea.addView(statePanel, new FrameLayout.LayoutParams(-1, -2));
        TextView help = link("找不到应用？检查系统设置", this::openSettings); body.addView(help);
        root.addOnLayoutChangeListener((v,l,t,r,b,oldL,oldT,oldR,oldB) -> {
            boolean compact = b-t < dp(385);
            help.setVisibility(compact ? View.GONE : View.VISIBLE);
            systemApps.setVisibility(compact ? View.GONE : View.VISIBLE);
            count.setVisibility(compact ? View.GONE : View.VISIBLE);
            toolbar.setVisibility(compact && search.hasFocus() ? View.GONE : View.VISIBLE);
        });
        if (installed.isEmpty()) showState("准备读取应用", "只显示本机可见、带启动入口的应用。", false, false);
        else filter();
    }

    private void showAccessCard() {
        LinearLayout card = column(); card.setPadding(dp(24), dp(26), dp(24), dp(24)); card.setBackground(background(CARD, 22));
        TextView emblem = text("应用", 16, INK, true); emblem.setGravity(Gravity.CENTER); emblem.setBackground(background(YELLOW, 17));
        card.addView(emblem, new LinearLayout.LayoutParams(dp(64), dp(64))); gap(card, 22);
        card.addView(text("先允许读取应用列表", 21, INK, true)); gap(card, 11);
        card.addView(text("用于展示手机中可创建分身的应用。列表仅在本机读取，你可以随时在「权限设置」关闭。", 14, MUTED, false)); gap(card, 23);
        card.addView(primary("允许读取应用列表", () -> {
            AppAccess.setEnabled(this, true); buildScreen(true); refresh();
        }), new LinearLayout.LayoutParams(-1, dp(54))); gap(card, 12);
        card.addView(text("部分手机可能还有额外的系统限制，开启后仍可前往系统设置检查。", 12, MUTED, false));
        body.addView(card); gap(body, 12); body.addView(link("暂不开启，返回", this::finish));
    }

    private void refresh() {
        if (!AppAccess.isEnabled(this)) { buildScreen(false); return; }
        if (!screenEnabled) buildScreen(true);
        if (scanTask != null) scanTask.cancel(true);
        final int request = ++generation;
        loading = true; icons.evictAll(); pendingIcons.clear();
        count.setText("正在读取已安装应用…"); showState("正在查找应用", "应用较多时可能需要几秒钟", true, false);
        scanTask = scanner.submit(() -> {
            List<AppEntry> found = new ArrayList<>(); String error = null;
            try {
                if (!AppAccess.isEnabled(this) || Thread.currentThread().isInterrupted()) return;
                PackageManager pm = getPackageManager();
                Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> candidates = pm.queryIntentActivities(launcher, 0);
                Map<String, AppEntry> unique = new LinkedHashMap<>();
                for (ResolveInfo resolved : candidates) {
                    if (Thread.currentThread().isInterrupted() || !AppAccess.isEnabled(this)) return;
                    if (resolved.activityInfo == null || !resolved.activityInfo.enabled) continue;
                    ApplicationInfo app = resolved.activityInfo.applicationInfo;
                    if (app == null || !app.enabled || getPackageName().equals(app.packageName)) continue;
                    boolean system = (app.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    boolean updated = (app.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                    if (system && !updated) continue;
                    if ((app.flags & ApplicationInfo.FLAG_SUSPENDED) != 0 || unique.containsKey(app.packageName)) continue;
                    String label;
                    try { label = app.loadLabel(pm).toString().trim(); } catch (RuntimeException unavailable) { label = app.packageName; }
                    if (label.isEmpty()) label = app.packageName;
                    unique.put(app.packageName, new AppEntry(app, label, system));
                }
                found.addAll(unique.values());
                Collator names = Collator.getInstance(Locale.SIMPLIFIED_CHINESE);
                found.sort((left, right) -> {
                    if (left.priority != right.priority) return left.priority ? -1 : 1;
                    int result = names.compare(left.label, right.label);
                    return result != 0 ? result : left.info.packageName.compareTo(right.info.packageName);
                });
            } catch (SecurityException denied) { error = "系统限制了应用列表访问。请检查本应用的系统权限或隐私设置，然后返回刷新。"; }
            catch (RuntimeException unavailable) { error = "暂时无法读取应用列表，请稍后重试。也可以前往系统设置检查是否有限制。"; }
            final String problem = error;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing() || request != generation) return;
                if (!AppAccess.isEnabled(this)) { buildScreen(false); return; }
                loading = false; installed.clear(); installed.addAll(found);
                if (problem != null) { visible.clear(); adapter.notifyDataSetChanged(); count.setText("读取未完成"); showState("暂时无法读取应用", problem, false, true); }
                else filter();
            });
        });
    }

    private void filter() {
        if (!screenEnabled || adapter == null) return;
        if (!AppAccess.isEnabled(this)) { buildScreen(false); return; }
        visible.clear(); String term = query.trim().toLowerCase(Locale.ROOT); int eligible = 0;
        for (AppEntry app : installed) {
            if (app.updatedSystem && !includeUpdated) continue;
            eligible++;
            if ((app.label + " " + app.info.packageName).toLowerCase(Locale.ROOT).contains(term)) visible.add(app);
        }
        count.setText(term.isEmpty() ? eligible + " 个可选应用 · 跨越运力优先" : "找到 " + visible.size() + " 个应用");
        adapter.notifyDataSetChanged();
        if (visible.isEmpty()) {
            if (!term.isEmpty()) showState("没有匹配的应用", "换个名称或包名试试，也可以清除搜索查看全部。", false, false);
            else showState("还没有可选应用", "先安装跨越运力等应用，再刷新列表。如果已安装却没有显示，可检查系统设置中的限制。", false, true);
        } else { statePanel.setVisibility(View.GONE); list.setVisibility(View.VISIBLE); }
    }

    private void showState(String title, String description, boolean progress, boolean retry) {
        list.setVisibility(View.GONE); statePanel.removeAllViews(); statePanel.setVisibility(View.VISIBLE);
        if (progress) {
            ProgressBar spinner = new ProgressBar(this); LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(32), dp(32));
            params.bottomMargin = dp(18); statePanel.addView(spinner, params);
        }
        statePanel.addView(text(title, 20, INK, true)); gap(statePanel, 10);
        statePanel.addView(text(description, 14, MUTED, false));
        if (retry) { gap(statePanel, 18); statePanel.addView(primary("重新读取", this::refresh)); statePanel.addView(link("打开系统设置", this::openSettings)); }
    }

    private void openSettings() {
        try {
            fromSettings = true;
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException unavailable) {
            fromSettings = false;
            Toast.makeText(this, "请在手机设置中找到“分身空间”，检查权限或隐私设置", Toast.LENGTH_LONG).show();
        }
    }

    private void choose(AppEntry app) {
        if (selected || loading) return;
        if (!AppAccess.isEnabled(this)) { buildScreen(false); return; }
        selected = true;
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_PACKAGE, app.info.packageName)); finish();
    }

    private void loadIcon(AppEntry app, ImageView target) {
        String packageName = app.info.packageName;
        Bitmap cached = icons.get(packageName); target.setImageBitmap(cached);
        if (cached != null || pendingIcons.contains(packageName) || iconWorker.isShutdown() || !AppAccess.isEnabled(this)) return;
        pendingIcons.add(packageName); int request = generation;
        iconWorker.execute(() -> {
            Bitmap bitmap = null;
            try {
                if (AppAccess.isEnabled(this) && !Thread.currentThread().isInterrupted()) {
                    Drawable icon = app.info.loadIcon(getPackageManager());
                    int size = Math.min(dp(56), 192);
                    bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                    icon.setBounds(0, 0, size, size); icon.draw(new Canvas(bitmap));
                }
            } catch (RuntimeException | OutOfMemoryError unavailable) { /* Placeholder remains visible. */ }
            final Bitmap result = bitmap;
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing() || request != generation || !AppAccess.isEnabled(this)) {
                    if (result != null) result.recycle(); return;
                }
                if (result != null) { icons.put(packageName, result); pendingIcons.remove(packageName); adapter.notifyDataSetChanged(); }
            });
        });
    }

    private final class AppAdapter extends BaseAdapter {
        @Override public int getCount() { return visible.size(); }
        @Override public AppEntry getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            AppRow row;
            if (recycled == null) {
                row = new AppRow(); LinearLayout shell = column(); shell.setPadding(0, 0, 0, dp(10));
                LinearLayout card = new LinearLayout(AppPickerActivity.this); card.setGravity(Gravity.CENTER_VERTICAL);
                card.setPadding(dp(16), dp(16), dp(14), dp(16)); card.setBackground(background(CARD, 18)); shell.addView(card);
                FrameLayout iconBox = new FrameLayout(AppPickerActivity.this); iconBox.setBackground(background(Color.WHITE, 14));
                TextView fallback = text("应用", 11, MUTED, false); fallback.setGravity(Gravity.CENTER); iconBox.addView(fallback, new FrameLayout.LayoutParams(-1, -1));
                row.icon = new ImageView(AppPickerActivity.this); row.icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iconBox.addView(row.icon, new FrameLayout.LayoutParams(-1, -1)); card.addView(iconBox, new LinearLayout.LayoutParams(dp(52), dp(52)));
                LinearLayout labels = column(); labels.setPadding(dp(14), 0, dp(8), 0);
                card.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
                row.name = text("", 17, INK, true); row.name.setSingleLine(); row.name.setEllipsize(android.text.TextUtils.TruncateAt.END); labels.addView(row.name);
                row.pkg = text("", 11, MUTED, false); row.pkg.setSingleLine(); row.pkg.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE); labels.addView(row.pkg);
                row.badge = text("优先显示", 11, 0xff90702a, false); labels.addView(row.badge);
                TextView arrow = text("›", 27, BLUE, false); arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO); card.addView(arrow);
                shell.setTag(row); recycled = shell;
            } else row = (AppRow) recycled.getTag();
            AppEntry app = getItem(position); row.name.setText(app.label); row.pkg.setText(app.info.packageName);
            row.badge.setVisibility(app.priority ? View.VISIBLE : View.GONE); row.icon.setContentDescription(null);
            loadIcon(app, row.icon); recycled.setContentDescription("选择 " + app.label + "，" + app.info.packageName);
            recycled.setOnClickListener(view -> choose(app)); return recycled;
        }
    }

    private static final class AppRow { ImageView icon; TextView name, pkg, badge; }
    private static final class AppEntry {
        final ApplicationInfo info; final String label; final boolean updatedSystem, priority;
        AppEntry(ApplicationInfo info, String label, boolean updatedSystem) {
            this.info = info; this.label = label; this.updatedSystem = updatedSystem; priority = label.contains("跨越运力");
        }
    }
    private final class SearchGlyph extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        SearchGlyph() { super(AppPickerActivity.this); paint.setColor(MUTED); paint.setStyle(Paint.Style.STROKE); paint.setStrokeWidth(dp(2)); }
        @Override protected void onDraw(Canvas canvas) {
            float unit = Math.min(getWidth(), getHeight()) / 24f;
            canvas.drawCircle(10 * unit, 10 * unit, 6 * unit, paint);
            canvas.drawLine(15 * unit, 15 * unit, 21 * unit, 21 * unit, paint);
        }
    }
}
