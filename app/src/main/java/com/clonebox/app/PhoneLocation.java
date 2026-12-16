package com.clonebox.app;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.location.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.widget.Toast;
import java.util.*;
import java.util.function.Consumer;

/** One foreground fix. No background registration or system location override. */
final class PhoneLocation {
    static final int REQUEST = 92;
    private static final String APPROX = Manifest.permission.ACCESS_COARSE_LOCATION;
    private static final String PRECISE = Manifest.permission.ACCESS_FINE_LOCATION;
    static boolean fine(Context c) { return c.checkSelfPermission(PRECISE)==PackageManager.PERMISSION_GRANTED; }
    static boolean allowed(Context c) { return fine(c) || c.checkSelfPermission(APPROX)==PackageManager.PERMISSION_GRANTED; }
    static boolean enabled(Context c) {
        LocationManager m = c.getSystemService(LocationManager.class);
        return m != null && m.isLocationEnabled();
    }
    static void ask(Activity a) {
        new AlertDialog.Builder(a).setTitle("允许读取手机位置？")
            .setMessage("点「我的位置」时获取一次手机定位，用于地图选点。地图会联网加载所在区域。分身与本应用共享系统权限，建议选择「仅这一次」。也可拒绝并手动选点。")
            .setNegativeButton("取消",null)
            .setPositiveButton("继续",(d,w)->a.requestPermissions(new String[]{APPROX,PRECISE},REQUEST)).show();
    }
    static void settings(Activity a, boolean app) {
        Intent i = app ? new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:"+a.getPackageName()))
                : new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS);
        try { a.startActivity(i); }
        catch (ActivityNotFoundException e) { Toast.makeText(a,"请在系统设置中管理定位权限",Toast.LENGTH_LONG).show(); }
    }
    static void denied(Activity a) {
        new AlertDialog.Builder(a).setTitle("手机定位未授权")
            .setMessage("仍可手动选点。需要手机定位时，可在系统设置中允许使用位置。")
            .setNegativeButton("关闭",null).setPositiveButton("去设置",(d,w)->settings(a,true)).show();
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<CancellationSignal> pending = new ArrayList<>();
    private Location best;
    private int requestId;
    private Consumer<Location> result;
    private final Runnable finish = () -> {
        Consumer<Location> callback = result; Location fix = best;
        cancel();
        if (callback != null) callback.accept(fix);
    };
    void cancel() {
        requestId++; handler.removeCallbacks(finish);
        for (CancellationSignal signal : pending) signal.cancel();
        pending.clear(); result=null; best=null;
    }
    void once(Activity a, Consumer<Location> callback) {
        cancel(); result=callback;
        int token = requestId;
        LocationManager m = a.getSystemService(LocationManager.class);
        if (m != null && allowed(a)) {
            for (String name : Arrays.asList(LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (!fine(a) && LocationManager.GPS_PROVIDER.equals(name)) continue;
                CancellationSignal signal = new CancellationSignal();
                try {
                    if (!m.isProviderEnabled(name)) continue;
                    pending.add(signal);
                    m.getCurrentLocation(name,signal,a.getMainExecutor(),l->{
                        if (requestId != token) return;
                        pending.remove(signal);
                        if (l != null && l.getElapsedRealtimeAgeMillis() < 60000
                                && Double.isFinite(l.getLatitude()) && Math.abs(l.getLatitude())<=90
                                && Double.isFinite(l.getLongitude()) && Math.abs(l.getLongitude())<=180) {
                            if (best==null || !best.hasAccuracy() || l.hasAccuracy() && l.getAccuracy()<best.getAccuracy()) best=l;
                            if (!fine(a) || (best.hasAccuracy() && best.getAccuracy()<=35)) { finish.run(); return; }
                            handler.removeCallbacks(finish); handler.postDelayed(finish,3000);
                        }
                        if (pending.isEmpty()) finish.run();
                    });
                } catch (IllegalArgumentException | SecurityException ignored) { pending.remove(signal); }
            }
        }
        if (pending.isEmpty()) finish.run(); else handler.postDelayed(finish,15000);
    }
}
