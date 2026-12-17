package com.clonebox.app;

import android.app.Application;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import com.lody.virtual.client.VClientImpl;
import com.lody.virtual.client.ipc.VirtualLocationManager;
import com.lody.virtual.remote.vloc.VLocation;

/** Isolates Application startup from Activity launch in slot zero of the local lab build. */
public final class LabStartup extends com.lody.virtual.client.stub.StubCP {
    @Override public Bundle call(String method, String pkg, Bundle extras) {
        VClientImpl client=VClientImpl.get();
        if (!"prepare".equals(method) || !"com.kyepartner.express".equals(pkg)
                || !"com.clonebox.devtest".equals(getContext().getPackageName())
                || client.getToken()==null || !pkg.equals(client.getCurrentPackage())) return null;
        CountDownLatch complete=new CountDownLatch(6);
        AtomicInteger matches=new AtomicInteger();
        new android.os.Handler(android.os.Looper.getMainLooper()).post(()->{
            if (!client.isBound()) client.bindApplication(pkg,pkg);
            Application app=client.getCurrentApplication();
            if (app==null) return;
            LocationManager manager=app.getSystemService(LocationManager.class);
            VLocation saved=VirtualLocationManager.get().getLocation();
            for (String provider:new String[]{"gps","network","fused"}) {
                try {
                    if (check(provider,manager.getLastKnownLocation(provider),saved)) matches.incrementAndGet();
                    complete.countDown();
                    manager.getCurrentLocation(provider,null,app.getMainExecutor(),l->{
                        if (check(provider,l,saved)) matches.incrementAndGet();
                        complete.countDown();
                    });
                } catch (RuntimeException e) { return; }
            }
        });
        Bundle reply=new Bundle();
        try { reply.putBoolean("ready",complete.await(3500,TimeUnit.MILLISECONDS)); }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); }
        reply.putInt("matches",matches.get());
        return reply;
    }
    private boolean check(String provider,Location l,VLocation expected) {
        return l!=null && l.isMock() && provider.equals(l.getProvider()) && expected!=null
                && l.getLatitude()==expected.latitude && l.getLongitude()==expected.longitude;
    }
}
