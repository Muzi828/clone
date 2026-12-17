package top.niunaijun.blackbox;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.ContentProviderClient;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;

import static top.niunaijun.blackbox.GuestAccess.*;
import top.niunaijun.blackbox.proxy.ProxyManifest;

/** Private UI shared by the signed host's card and the guest's own settings links. */
public final class AccessActivity extends Activity {
    private static final int INK = 0xff151a24, MUTED = 0xff647188, BLUE = 0xff4263eb, BG = 0xfff4f6fa;
    private ContentProviderClient engineConnection;
    private String pkg, card, title;
    private int user, section;
    private LinearLayout page;
    private final Switch[] switches = new Switch[BACKGROUND + 1];
    private final TextView[] notes = new TextView[BACKGROUND + 1];
    private TextView listSettings, locationSettings, testNotice;
    private int returningFromSettings;

    static Intent intent(String pkg, int user, int section) {
        return new Intent().setClassName(LabApplication.ID, AccessActivity.class.getName())
                .putExtra("pkg", pkg).putExtra("user", user).putExtra("section", section);
    }

    private boolean valid() {
        if (pkg == null || user < 0) return false;
        SharedPreferences ids = getSharedPreferences("instances", MODE_PRIVATE);
        String bound = ids.getString("card." + user, null);
        if (bound == null || (card != null && !bound.equals(card))
                || ids.getInt("user." + bound, -1) != user
                || !pkg.equals(ids.getString("pkg." + bound, null))) return false;
        card = bound;
        title = ids.getString("name." + bound, pkg);
        return true;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        pkg = getIntent().getStringExtra("pkg");
        user = getIntent().getIntExtra("user", -1);
        section = getIntent().getIntExtra("section", 0);
        if (state != null) returningFromSettings = state.getInt("returning");
        if (!valid()) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(Color.WHITE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        LinearLayout root = stack(true);
        root.setBackgroundColor(BG);
        LinearLayout header = stack(false);
        TextView back = label("‹", 33, INK, false);
        back.setGravity(Gravity.CENTER);
        back.setContentDescription("返回");
        back.setOnClickListener(v -> finish());
        header.addView(back, dp(52), dp(54));
        TextView heading = label("权限设置", 18, INK, true);
        heading.setGravity(Gravity.CENTER);
        header.addView(heading, weight());
        header.addView(new View(this), dp(52), 1);
        root.addView(header, -1, dp(56));
        ScrollView scroll = new ScrollView(this);
        page = stack(true);
        page.setPadding(dp(16), dp(10), dp(16), dp(24));
        scroll.addView(page);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout identity = panel(0);
        LinearLayout app = stack(false);
        ImageView icon = new ImageView(this);
        try { icon.setImageDrawable(getPackageManager().getApplicationIcon(pkg)); }
        catch (PackageManager.NameNotFoundException ignored) { icon.setImageResource(android.R.drawable.sym_def_app_icon); }
        app.addView(icon, dp(42), dp(42));
        app.addView(new View(this), dp(12), 1);
        TextView name = label(title, 18, INK, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        app.addView(name, weight());
        TextView scope = label("仅此分身", 12, BLUE, true);
        scope.setPadding(dp(10), dp(5), dp(10), dp(5));
        scope.setBackground(round(0xffeaf2ff, 16));
        app.addView(scope);
        identity.addView(app, -1, dp(52));
        LinearLayout location = preference(LOCATION, "位置服务");
        locationSettings = link(location, "授权分身定位", this::locationPermission);
        if (declaresBackground()) preference(BACKGROUND, "后台定位");
        LinearLayout notifications = preference(NOTIFY, "允许通知");
        link(notifications, "系统通知设置", () -> system(NOTIFY));
        testNotice = link(notifications, "发送测试通知", () -> {
            if (valid()) toast(GuestNotifications.test(this, pkg, user)
                    ? "测试通知已发送" : "请检查系统通知设置");
        });
        LinearLayout inventory = preference(APPS, "获取所有应用列表");
        listSettings = link(inventory, "系统应用权限", () -> system(APPS));
        TextView note = label("系统授权由兼容组件共用。上方开关仅控制当前分身。", 13, MUTED, false);
        note.setPadding(dp(6), dp(3), dp(6), dp(8));
        page.addView(note);
        setContentView(root);
    }

    @Override protected void onStart() {
        super.onStart();
        if (!isFinishing() && engineConnection == null)
            engineConnection = getContentResolver().acquireUnstableContentProviderClient(ProxyManifest.getBindProvider());
    }
    @Override protected void onStop() {
        if (engineConnection != null) { engineConnection.close(); engineConnection = null; }
        super.onStop();
    }
    private boolean declaresBackground() {
        try {
            String[] names = getPackageManager().getPackageInfo(pkg, PackageManager.GET_PERMISSIONS).requestedPermissions;
            return names != null && java.util.Arrays.asList(names).contains(Manifest.permission.ACCESS_BACKGROUND_LOCATION);
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) { return false; }
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("returning", returningFromSettings);
    }
    @Override protected void onResume() {
        super.onResume();
        if (returningFromSettings == LOCATION || returningFromSettings == BACKGROUND) {
            int bit = returningFromSettings;
            returningFromSettings = 0;
            if (granted(bit) && valid() && (bit == LOCATION || declaresBackground())) save(bit, true);
        }
        refresh();
    }
    private boolean fine() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }
    private boolean granted(int bit) {
        if (bit == BACKGROUND) return granted(LOCATION) &&
                checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (bit == LOCATION) return fine() ||
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (bit == APPS) return listAllowed(this);
        return checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                && getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    private void refresh() {
        if (isFinishing() || page == null) return;
        if (!valid()) { finish(); return; }
        for (int bit : new int[]{LOCATION, NOTIFY, APPS})
            switches[bit].setChecked(enabled(pkg, user, bit));
        boolean authorized = granted(LOCATION);
        String mode = !GuestLocation.configured(pkg, user) ? "未同步位置" :
                GuestLocation.system(pkg, user) ? "跟随系统" : "使用指定地址";
        boolean active = enabled(pkg, user, LOCATION) && authorized;
        switches[LOCATION].setChecked(active);
        notes[LOCATION].setText(mode + " · " + (!authorized ? "分身定位未授权" :
                !active ? "此分身已关闭" : fine() ? "精确位置" : "大致位置"));
        locationSettings.setText(authorized ? "系统定位权限   ›" : "授权分身定位   ›");
        if (switches[BACKGROUND] != null) {
            boolean always = granted(BACKGROUND);
            boolean activeBackground = active && always && background(pkg, user);
            switches[BACKGROUND].setChecked(activeBackground);
            notes[BACKGROUND].setText(!active ? "请先开启位置服务" :
                    !always ? "需在定位权限中选择「始终允许」" :
                    activeBackground ? "已开启 · " + mode : "系统已始终允许 · 此分身未开启");
        }
        notes[NOTIFY].setText(status(NOTIFY, "接收此分身发出的通知"));
        testNotice.setVisibility(switches[NOTIFY].isChecked() && granted(NOTIFY) ? View.VISIBLE : View.GONE);
        notes[APPS].setText(status(APPS, "允许读取系统可见的已安装应用"));
        listSettings.setText(needsListPermission() ? "系统应用列表权限   ›" : "系统应用权限   ›");
    }

    private String status(int bit, String on) {
        if (!granted(bit)) return switches[bit].isChecked() ? "系统未授权，暂不可用" : "已关闭 · 系统未授权";
        return switches[bit].isChecked() ? on : "此分身已关闭";
    }

    private void toggle(int bit) {
        if (!valid()) { finish(); return; }
        boolean turnOn = !enabled(pkg, user, bit) || (bit == LOCATION && !granted(LOCATION));
        if (bit == BACKGROUND && !granted(BACKGROUND)) turnOn = true;
        refresh();
        if (!turnOn) { save(bit, false); return; }
        if (bit == BACKGROUND) {
            if (!location(pkg, user) || !granted(LOCATION)) {
                toast("请先开启位置服务"); return;
            }
            boolean always = granted(BACKGROUND);
            new AlertDialog.Builder(this).setTitle("允许此分身在后台定位？")
                    .setMessage("「" + title + "」退到后台后仍可用指定地址，跟随系统时可获取手机的实际位置。"
                            + (always ? "" : "请在「分身空间 · 兼容引擎」的定位权限中选择「始终允许」。"))
                    .setNegativeButton("取消", null)
                    .setPositiveButton(always ? "允许" : "去设置", (dialog, which) -> {
                        if (!valid() || !declaresBackground() || !location(pkg, user)) return;
                        if (granted(BACKGROUND)) save(BACKGROUND, true);
                        else {
                            returningFromSettings = BACKGROUND;
                            system(BACKGROUND);
                        }
                    }).show();
            return;
        }
        if (bit == LOCATION) {
            if (granted(LOCATION)) save(LOCATION, true);
            else locationPermission();
            return;
        }
        if (bit == APPS) {
            new AlertDialog.Builder(this).setTitle("允许获取应用列表？")
                    .setMessage("「" + title + "」将可读取手机上系统允许查看的已安装应用。")
                    .setNegativeButton("取消", null).setPositiveButton("允许", (d,w) -> enable(bit)).show();
        } else enable(bit);
    }

    private void locationPermission() {
        if (!valid()) { finish(); return; }
        if (granted(LOCATION)) { system(LOCATION); return; }
        new AlertDialog.Builder(this).setTitle("开启分身定位？")
                .setMessage("系统将授权分身空间兼容组件。开启位置服务的分身有指定地址时使用该地址，未指定时使用手机的前台位置。")
                .setNegativeButton("取消", null).setPositiveButton("继续", (d,w) -> {
                    if (granted(LOCATION)) { save(LOCATION, true); return; }
                    try {
                        requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,
                                Manifest.permission.ACCESS_FINE_LOCATION}, LOCATION);
                    } catch (RuntimeException unavailable) { offerSettings(LOCATION); }
                }).show();
    }

    private void enable(int bit) {
        if (!valid()) { finish(); return; }
        if (granted(bit)) { save(bit, true); return; }
        String permission = bit == NOTIFY ? Manifest.permission.POST_NOTIFICATIONS : MIUI_LIST;
        if ((bit == NOTIFY || needsListPermission())
                && checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(new String[]{permission}, bit); return; }
            catch (RuntimeException unavailable) { /* Offer system controls below. */ }
        }
        offerSettings(bit);
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        if (code == LOCATION) {
            if (granted(LOCATION)) save(LOCATION, true);
            else { refresh(); offerSettings(LOCATION); }
            return;
        }
        if (code != NOTIFY && code != APPS) return;
        if (results.length == 1 && results[0] == PackageManager.PERMISSION_GRANTED && granted(code))
            save(code, true);
        else { refresh(); offerSettings(code); }
    }

    private void offerSettings(int bit) {
        if (isFinishing() || isDestroyed()) return;
        new AlertDialog.Builder(this).setTitle("系统尚未授权")
                .setMessage("请在兼容组件的系统设置中允许访问，再回来开启此分身。")
                .setNegativeButton("取消", null).setPositiveButton("去设置", (d,w) -> {
                    returningFromSettings = bit == LOCATION ? LOCATION : 0;
                    system(bit);
                }).show();
    }

    private void save(int bit, boolean value) {
        if (!valid()) { finish(); return; }
        if (!GuestAccess.set(pkg, user, bit, value)) toast("未能保存，请重试");
        else if (bit == NOTIFY && !value) GuestNotifications.cancel(this, pkg, user);
        refresh();
    }

    private void system(int bit) {
        if (bit == NOTIFY && open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()))) return;
        if (bit == APPS && needsListPermission() && open(new Intent(MIUI_EDITOR)
                .setPackage("com.miui.securitycenter").putExtra("extra_pkgname", getPackageName()))) return;
        if (!open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))))
            toast("请到系统设置中查看分身空间兼容组件");
    }

    private boolean open(Intent intent) {
        try { startActivity(intent); return true; }
        catch (RuntimeException unavailable) { return false; }
    }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, -2, 1); }
    private LinearLayout stack(boolean vertical) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (!vertical) box.setGravity(Gravity.CENTER_VERTICAL);
        return box;
    }
    private TextView label(String value, int size, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setText(value); label.setTextSize(size); label.setTextColor(color);
        if (bold) label.setTypeface(null, Typeface.BOLD);
        return label;
    }
    private GradientDrawable round(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color); bg.setCornerRadius(dp(radius));
        return bg;
    }
    private LinearLayout panel(int bit) {
        LinearLayout box = stack(true);
        GradientDrawable background = round(Color.WHITE, 18);
        if (bit != 0 && bit == section) background.setStroke(dp(1), 0xffa8c6fa);
        box.setBackground(background);
        box.setPadding(dp(18), dp(12), dp(18), dp(12));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(12);
        page.addView(box, params);
        return box;
    }
    private LinearLayout preference(int bit, String name) {
        LinearLayout box = panel(bit);
        LinearLayout line = stack(false);
        LinearLayout text = stack(true);
        text.addView(label(name, 16, INK, true));
        notes[bit] = label("", 13, MUTED, false);
        notes[bit].setPadding(0, dp(5), dp(8), 0);
        text.addView(notes[bit]);
        line.addView(text, weight());
        Switch toggle = switches[bit] = new Switch(this);
        toggle.setContentDescription(name);
        toggle.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        toggle.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{BLUE, 0xffc6cedb}));
        toggle.setOnClickListener(v -> toggle(bit));
        line.setOnClickListener(v -> toggle.performClick());
        line.addView(toggle, -2, dp(48));
        line.setMinimumHeight(dp(57));
        box.addView(line, -1, -2);
        return box;
    }
    private TextView link(LinearLayout box, String name, Runnable action) {
        TextView link = label(name + "   ›", 14, BLUE, false);
        link.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        link.setOnClickListener(v -> action.run());
        box.addView(link, -1, dp(46));
        return link;
    }
}
