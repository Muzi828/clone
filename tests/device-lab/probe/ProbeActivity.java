package com.clonebox.probe;

import android.app.Activity;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Reads only. Report fixed test point labels and mock flags, never actual location or app data. */
public final class ProbeActivity extends Activity {
    private static final String[] PROVIDERS = {LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER};
    private final Set<String> pending = new HashSet<>(Arrays.asList(PROVIDERS));
    private final LocationListener updates = point -> {
        if (pending.remove(point.getProvider())) record("监听",point.getProvider(),point);
        if (pending.isEmpty()) stopUpdates();
    };
    private TextView report;
    private LocationManager manager;
    private int completed;
    private String expected;
    private boolean valid=true;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        report=new TextView(this);
        report.setTextSize(16);
        report.setPadding(48,150,48,48);
        report.setText("分身空间 · 定位验证\n\n");
        setContentView(report);
        manager=getSystemService(LocationManager.class);
        for (String provider:PROVIDERS) {
            try {
                record("缓存",provider,manager.getLastKnownLocation(provider));
                manager.getCurrentLocation(provider,null,getMainExecutor(),l->record("回调",provider,l));
                manager.requestLocationUpdates(provider,1000L,0f,getMainExecutor(),updates);
            } catch (RuntimeException e) {
                valid=false;
                show(provider+" 定位异常 "+e.getClass().getSimpleName());
            }
        }
        report.postDelayed(()->{
            if (isDestroyed() || completed==PROVIDERS.length*3) return;
            stopUpdates();
            show("location checks timeout count="+completed);
        },5000);
    }

    private void stopUpdates() {
        if (manager!=null) manager.removeUpdates(updates);
    }
    @Override protected void onDestroy() {
        stopUpdates();
        super.onDestroy();
    }
    private void record(String api,String provider,Location l) {
        if (isDestroyed()) return;
        String which=matches(l,31.2304,121.4737)?"A":matches(l,39.9042,116.4074)?"B":"其他";
        if (expected==null) expected=which;
        boolean mock=l!=null && l.isMock();
        boolean same=l!=null && provider.equals(l.getProvider());
        valid &= mock && same && !"其他".equals(which) && expected.equals(which);
        show(provider+" "+api+" "+which+" · mock="+mock+" · provider="+same);
        if (++completed==PROVIDERS.length*3) show("location checks="+valid+" point="+expected+" count="+completed);
    }
    private void show(String text) {
        report.append(text+"\n");
        Log.i("CloneBoxTest",text);
    }
    private boolean matches(Location l,double lat,double lon) {
        return l!=null && Math.abs(l.getLatitude()-lat)<1e-7 && Math.abs(l.getLongitude()-lon)<1e-7;
    }
}
