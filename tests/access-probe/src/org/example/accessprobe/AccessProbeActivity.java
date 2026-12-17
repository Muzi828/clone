package org.example.accessprobe;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;
import java.util.UUID;

/** Offline, manual checks. Never requests permissions or reports a coordinate or package list. */
public final class AccessProbeActivity extends Activity {
    private static final String TAG = "CloneBoxAccessProbe";
    // Deliberately identical for every instance, to exercise the engine's isolation.
    private static final String CHANNEL = "access_probe";
    private static final int NOTICE = 1701;
    private NotificationManager notices;
    private TextView summary;
    private TextView callbacks;
    private LocationCheck running;
    private LinearLayout body;
    private String card;
    private boolean guest;

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }

    private String cardLabel() {
        SharedPreferences prefs = getSharedPreferences("probe", MODE_PRIVATE);
        String id = prefs.getString("card", null);
        if (id == null) {
            id = UUID.randomUUID().toString().substring(0, 6);
            prefs.edit().putString("card", id).apply();
        }
        return id;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String data = getApplicationInfo().dataDir;
        guest = data != null && data.matches(".*/com\\.clonebox\\.compat/blackbox/data/user/[0-9]+/org\\.example\\.accessprobe");
        card = guest ? cardLabel() : null;
        notices = getSystemService(NotificationManager.class);
        ScrollView screen = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(18), dp(22), dp(18), dp(18));
        screen.addView(body);
        TextView title = new TextView(this);
        title.setTextSize(21);
        title.setTextColor(0xff192447);
        title.setText(guest ? "权限验收探针 · " + card : "权限验收探针");
        body.addView(title);
        summary = new TextView(this);
        summary.setTextColor(Color.DKGRAY);
        summary.setTextSize(16);
        summary.setLineSpacing(dp(5), 1);
        summary.setPadding(0, dp(18), 0, dp(18));
        body.addView(summary);
        if (guest) {
            button("位置设置", () -> startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));
            button("通知设置", () -> startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())));
            button("应用详情", () -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null))));
            button("发送测试通知", this::send);
            button("清理本卡通知", () -> {
                notices.cancel(NOTICE);
                toast("已请求清理本卡测试通知");
            });
            button("刷新状态", this::refresh);
            button("检测单次和持续定位", this::testCallbacks);
            callbacks = new TextView(this);
            callbacks.setTextSize(15);
            callbacks.setTextColor(Color.DKGRAY);
            callbacks.setPadding(0, dp(8), 0, dp(12));
            callbacks.setText("点上方按钮检查 GPS 回调，最多 6 秒。仅记录返回类型。");
            body.addView(callbacks);
            if ("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE)) {
                TextView report = new TextView(this);
                report.setTextSize(15);
                report.setTextColor(Color.DKGRAY);
                button("网络位置隐私自测", () -> testNetworkPrivacy(report));
                body.addView(report);
            }
        }
        setContentView(screen);
    }

    private void button(String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setGravity(Gravity.CENTER);
        button.setOnClickListener(v -> {
            try { action.run(); }
            catch (RuntimeException failure) { toast("操作失败 · " + failure.getClass().getSimpleName()); }
        });
        body.addView(button, -1, dp(53));
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override protected void onPause() {
        if (running != null) running.finish("已停止");
        super.onPause();
    }

    private static String kind(Location value) {
        return value == null ? "无位置" : value.isMock() ? "模拟位置" : "系统位置";
    }

    private static String presence(List<?> values) {
        return values == null || values.isEmpty() ? "无数据" : "有数据";
    }

    private static String ssidStatus(String value) {
        return value == null || value.isEmpty() || "\"\"".equals(value)
                || WifiManager.UNKNOWN_SSID.equals(value) ? "隐藏" : "可见";
    }

    private static String bssidStatus(String value) {
        return value == null || value.isEmpty() || "02:00:00:00:00:00".equals(value)
                || "00:00:00:00:00:00".equals(value) ? "隐藏" : "可见";
    }

    // Manual AVD-only check. No scans are started; only categorical results leave this method.
    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    private void testNetworkPrivacy(TextView report) {
        String scans, ssid, bssid, cells, cellLocation;
        try {
            WifiManager wifi = getApplicationContext().getSystemService(WifiManager.class);
            scans = wifi == null ? "无服务" : presence(wifi.getScanResults());
        } catch (RuntimeException error) { scans = error.getClass().getSimpleName(); }
        try {
            WifiManager wifi = getApplicationContext().getSystemService(WifiManager.class);
            WifiInfo info = wifi == null ? null : wifi.getConnectionInfo();
            ssid = info == null ? "无数据" : ssidStatus(info.getSSID());
            bssid = info == null ? "无数据" : bssidStatus(info.getBSSID());
        } catch (RuntimeException error) { ssid = bssid = error.getClass().getSimpleName(); }
        try {
            TelephonyManager phone = getSystemService(TelephonyManager.class);
            cells = phone == null ? "无服务" : presence(phone.getAllCellInfo());
        } catch (RuntimeException error) { cells = error.getClass().getSimpleName(); }
        try {
            TelephonyManager phone = getSystemService(TelephonyManager.class);
            cellLocation = phone == null ? "无服务" : phone.getCellLocation() == null ? "无数据" : "有数据";
        } catch (RuntimeException error) { cellLocation = error.getClass().getSimpleName(); }
        report.setText("Wi-Fi 扫描  " + scans + "\nSSID  " + ssid + "    BSSID  " + bssid
                + "\n基站列表  " + cells + "    基站位置  " + cellLocation);
        Log.i(TAG, "scanResults=" + scans + " ssid=" + ssid + " bssid=" + bssid
                + " allCellInfo=" + cells + " cellLocation=" + cellLocation);
    }

    private String permission(String name, boolean viaPackageManager) {
        try {
            int result = viaPackageManager ? getPackageManager().checkPermission(name, getPackageName())
                    : checkSelfPermission(name);
            return Boolean.toString(result == PackageManager.PERMISSION_GRANTED);
        } catch (RuntimeException unavailable) {
            return "查询失败";
        }
    }

    @SuppressLint("MissingPermission")
    private void refresh() {
        if (!guest) {
            summary.setText("请将本应用添加到分身空间，从分身卡片打开。");
            return;
        }
        String fine = permission(Manifest.permission.ACCESS_FINE_LOCATION, false);
        String coarse = permission(Manifest.permission.ACCESS_COARSE_LOCATION, false);
        String background = permission(Manifest.permission.ACCESS_BACKGROUND_LOCATION, false);
        String pmFine = permission(Manifest.permission.ACCESS_FINE_LOCATION, true);
        String pmCoarse = permission(Manifest.permission.ACCESS_COARSE_LOCATION, true);
        String pmBackground = permission(Manifest.permission.ACCESS_BACKGROUND_LOCATION, true);
        String mock = "未知", enabled = "未知", count = "未知", config = "检查失败";
        String cacheType = "检查失败", configType = "检查失败";
        try {
            Location cached = getSystemService(LocationManager.class)
                    .getLastKnownLocation(LocationManager.GPS_PROVIDER);
            mock = cached != null && cached.isMock() ? "可用" : "不可用";
            cacheType = kind(cached);
        } catch (SecurityException denied) { mock = "不可用"; cacheType = "拒绝访问"; }
        catch (RuntimeException ignored) { }
        try {
            Location cached = createConfigurationContext(new Configuration())
                    .getSystemService(LocationManager.class).getLastKnownLocation(LocationManager.GPS_PROVIDER);
            config = cached == null ? "无值" : cached.isMock() ? "mock" : "其他位置";
            configType = kind(cached);
        } catch (SecurityException denied) { config = configType = "拒绝访问"; }
        catch (RuntimeException ignored) { }
        try { enabled = notices.areNotificationsEnabled() ? "开启" : "关闭"; }
        catch (RuntimeException ignored) { }
        try { count = String.valueOf(getPackageManager().getInstalledApplications(0).size()); }
        catch (RuntimeException ignored) { }
        summary.setText("模拟定位  " + mock + "    缓存  " + cacheType
                + "\n位置权限（自身 / 包管理器）"
                + "\n精确  " + fine + " / " + pmFine
                + "\n大致  " + coarse + " / " + pmCoarse
                + "\n后台  " + background + " / " + pmBackground
                + "\n新配置上下文缓存  " + configType + "\n通知  " + enabled + "\n可见应用数  " + count);
        Log.i(TAG, "mock=" + mock + " notifications=" + enabled + " apps=" + count
                + " fine=" + fine + " coarse=" + coarse + " config=" + config
                + " cacheType=" + cacheType + " configType=" + configType
                + " background=" + background + " pmFine=" + pmFine + " pmCoarse=" + pmCoarse
                + " pmBackground=" + pmBackground);
    }

    private void testCallbacks() {
        if (!guest) return;
        if (running != null) running.finish("已停止");
        refresh();
        running = new LocationCheck();
        running.start();
    }

    // Keep only the classification and a count. No Location objects survive a callback.
    private final class LocationCheck implements LocationListener {
        private final LocationManager manager = getSystemService(LocationManager.class);
        private final CancellationSignal signal = new CancellationSignal();
        private final Handler timer = new Handler(Looper.getMainLooper());
        private String single, updates;
        private int received;
        private boolean registered;

        @SuppressLint("MissingPermission")
        void start() {
            timer.postDelayed(() -> finish("超时未回调"), 6000);
            try {
                manager.getCurrentLocation(LocationManager.GPS_PROVIDER, signal, getMainExecutor(), value -> {
                    if (running != this) return;
                    single = kind(value);
                    report();
                });
            } catch (SecurityException denied) { single = "拒绝访问"; }
            catch (RuntimeException failure) { single = "请求失败"; }
            try {
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, getMainExecutor(), this);
                registered = true;
            } catch (SecurityException denied) { updates = "拒绝访问"; }
            catch (RuntimeException failure) { updates = "请求失败"; }
            report();
        }

        @Override public void onLocationChanged(Location value) {
            if (running != this) return;
            String type = kind(value);
            if (received == 0) updates = type;
            else if (!type.equals(updates)) updates = updates + "→" + type;
            received++;
            report();
        }

        private void report() {
            if (running != this) return;
            if (single != null && (received >= 2 || (!registered && updates != null))) {
                finish("完成");
            } else {
                display("检测中");
            }
        }

        void finish(String reason) {
            if (running != this) return;
            running = null;
            timer.removeCallbacksAndMessages(null);
            try { signal.cancel(); } catch (RuntimeException ignored) { }
            if (registered) {
                try { manager.removeUpdates(this); } catch (RuntimeException ignored) { }
            }
            display(reason);
        }

        private void display(String fallback) {
            String current = single == null ? fallback : single;
            String stream = updates == null ? fallback : updates;
            callbacks.setText("单次定位  " + current + "\n持续定位  " + stream + "（" + received + " 次）");
            Log.i(TAG, "getCurrentLocation=" + current + " requestLocationUpdates=" + stream
                    + " count=" + received);
        }
    }

    @SuppressLint("MissingPermission")
    private void send() {
        if (!notices.areNotificationsEnabled()) {
            toast("通知开关已关闭");
            return;
        }
        notices.createNotificationChannel(new NotificationChannel(CHANNEL, "分身测试通知",
                NotificationManager.IMPORTANCE_DEFAULT));
        Notification notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("分身测试通知 · " + card)
                .setContentText("由本卡手动发送，可在探针中清理")
                .setOnlyAlertOnce(true).build();
        notices.notify(NOTICE, notification);
        toast("已请求发送本卡通知");
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
