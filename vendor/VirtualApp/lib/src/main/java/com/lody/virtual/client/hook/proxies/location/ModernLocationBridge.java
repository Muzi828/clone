package com.lody.virtual.client.hook.proxies.location;

import android.location.Location;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import com.lody.virtual.client.hook.base.MethodProxy;
import com.lody.virtual.client.ipc.VirtualLocationManager;
import com.lody.virtual.remote.vloc.VLocation;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.concurrent.ConcurrentHashMap;

/** Android 12+ listener signatures. Virtual data is explicitly marked as mock. */
final class ModernLocationBridge extends MethodProxy {
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final ConcurrentHashMap<IBinder,Runnable> LISTENERS = new ConcurrentHashMap<>();
    private final String name;
    ModernLocationBridge(String name) { this.name=name; }
    @Override public String getMethodName() { return name; }
    @Override public Object call(Object who, Method method, Object... args) throws Throwable {
        if (!isFakeLocationEnable()) {
            if (!isAppProcess()) return super.call(who, method, args);
            // An unconfigured guest must not inherit the host's real-location grant.
            for (Object arg : args) if (arg instanceof IInterface) {
                IInterface listener = (IInterface) arg;
                if (name.equals("unregisterLocationListener")) {
                    Runnable previous = LISTENERS.remove(listener.asBinder());
                    if (previous != null) HANDLER.removeCallbacks(previous);
                }
                if (name.equals("getCurrentLocation") &&
                        "android.location.ILocationCallback".equals(listener.asBinder().getInterfaceDescriptor())) {
                    HANDLER.post(() -> deliverEmpty(listener));
                }
            }
            return MethodProxies.emptyResult(method);
        }
        if (name.equals("hasProvider") || name.equals("isProviderEnabledForUser") || name.equals("isLocationEnabledForUser")) return true;
        if (name.equals("registerGnssStatusCallback") || name.equals("unregisterGnssStatusCallback")
                || name.equals("registerGnssNmeaCallback") || name.equals("unregisterGnssNmeaCallback")) return null;
        if (name.equals("registerLocationPendingIntent"))
            throw new UnsupportedOperationException("CloneBox preview does not support background PendingIntent location");
        if (name.equals("unregisterLocationPendingIntent")) return null;
        Object listener=null;
        String descriptor=name.equals("getCurrentLocation") ? "android.location.ILocationCallback" : "android.location.ILocationListener";
        for(Object arg:args) if(arg instanceof IInterface) {
            try { if(descriptor.equals(((IInterface)arg).asBinder().getInterfaceDescriptor())) { listener=arg; break; } }
            catch(Exception ignored) {}
        }
        if(listener==null) throw new IllegalStateException("Unsupported location listener signature: "+name);
        IBinder key=((IInterface)listener).asBinder();
        if(name.equals("unregisterLocationListener")) {
            Runnable previous=LISTENERS.remove(key); if(previous!=null) HANDLER.removeCallbacks(previous); return null;
        }
        Object callback=listener;
        if(name.equals("getCurrentLocation")) { HANDLER.post(() -> deliver(callback, true)); return null; }
        Runnable previous=LISTENERS.remove(key); if(previous!=null) HANDLER.removeCallbacks(previous);
        Runnable task=new Runnable() {
            @Override public void run() {
                if(LISTENERS.get(key)!=this) return;
                if (!key.isBinderAlive() || !deliver(callback,false)) { LISTENERS.remove(key,this); return; }
                HANDLER.postDelayed(this,2000);
            }
        };
        LISTENERS.put(key,task); HANDLER.post(task); return null;
    }
    private static boolean deliver(Object callback, boolean single) {
        try {
            if (VirtualLocationManager.get().getMode() == VirtualLocationManager.MODE_CLOSE) {
                if (single) deliverEmpty(callback);
                return false;
            }
            VLocation saved=VirtualLocationManager.get().getLocation();
            if(saved==null) {
                if (single) deliverEmpty(callback);
                return false;
            }
            Location location=saved.toSysLocation();
            for(Method m:callback.getClass().getMethods()) {
                if(single && m.getName().equals("onLocation") && m.getParameterTypes().length==1) {
                    m.setAccessible(true); m.invoke(callback,location); return true;
                }
                if(!single && m.getName().equals("onLocationChanged") && m.getParameterTypes().length==2) {
                    m.setAccessible(true); m.invoke(callback,Collections.singletonList(location),null); return true;
                }
            }
        } catch(Throwable error) { android.util.Log.e("CloneBoxLocation","Virtual callback failed",error); }
        return false;
    }

    private static void deliverEmpty(Object callback) {
        try {
            for (Method method : callback.getClass().getMethods()) {
                if (method.getName().equals("onLocation") && method.getParameterTypes().length == 1) {
                    method.setAccessible(true); method.invoke(callback, new Object[]{null}); return;
                }
            }
        } catch (Throwable error) {
            android.util.Log.e("CloneBoxLocation", "Empty location callback failed", error);
        }
    }
}
