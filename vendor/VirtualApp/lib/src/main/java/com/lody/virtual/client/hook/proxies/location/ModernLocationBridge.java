package com.lody.virtual.client.hook.proxies.location;

import android.location.Location;
import android.location.LocationManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import com.lody.virtual.client.VClientImpl;
import com.lody.virtual.client.hook.base.StaticMethodProxy;
import com.lody.virtual.client.ipc.VirtualLocationManager;
import com.lody.virtual.remote.vloc.VLocation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Android 12+ guest location calls. Only the current clone's configured test point is available. */
final class ModernLocationBridge extends StaticMethodProxy {
    // The library compiles against SDK 30, before FUSED_PROVIDER became public.
    private static final List<String> PROVIDERS = Arrays.asList(LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER, "fused", LocationManager.PASSIVE_PROVIDER);
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    // LocationManager may share one listener transport across several providers.
    // All registration changes and callbacks run on the same handler.
    private static final Map<IBinder, Map<String, Runnable>> LISTENERS = new HashMap<>();

    ModernLocationBridge(String name) { super(name); }

    @Override public Object call(Object who, Method method, Object... args) {
        String provider = args != null && args.length > 0 && args[0] instanceof String ? (String) args[0] : null;
        switch (getMethodName()) {
            case "getLastKnownLocation":
            case "getLastLocation":
                return location(provider);
            case "isLocationEnabledForUser":
                return configured();
            case "hasProvider":
            case "isProviderEnabled":
            case "isProviderEnabledForUser":
                return PROVIDERS.contains(provider) && configured();
            case "getProviders":
            case "getAllProviders":
                return configured() ? new ArrayList<>(PROVIDERS) : Collections.emptyList();
            case "getBestProvider":
                return configured() ? LocationManager.GPS_PROVIDER : null;
            case "getCurrentLocation": {
                IInterface callback = listener(args, "android.location.ILocationCallback");
                HANDLER.post(() -> deliver(callback, provider, true));
                return null;
            }
            case "registerLocationListener": {
                IInterface callback = listener(args, "android.location.ILocationListener");
                if (PROVIDERS.contains(provider) && configured()) {
                    HANDLER.post(() -> register(callback, provider));
                }
                return MethodProxies.emptyResult(method);
            }
            case "unregisterLocationListener": {
                IBinder key = listener(args, "android.location.ILocationListener").asBinder();
                HANDLER.post(() -> {
                    Map<String, Runnable> tasks = LISTENERS.remove(key);
                    if (tasks != null) for (Runnable task : tasks.values()) HANDLER.removeCallbacks(task);
                });
                return MethodProxies.emptyResult(method);
            }
            case "registerLocationPendingIntent":
                throw new UnsupportedOperationException("CloneBox does not support background PendingIntent location");
            default:
                // No platform fallback for unsupported callbacks, commands or data sources.
                return MethodProxies.emptyResult(method);
        }
    }

    private static boolean configured() {
        return VClientImpl.get().isBound()
                && VirtualLocationManager.get().getMode() == VirtualLocationManager.MODE_USE_SELF;
    }

    private static Location location(String provider) {
        if (!PROVIDERS.contains(provider) || !configured()) return null;
        VLocation saved = VirtualLocationManager.get().getLocation();
        if (saved == null) return null;
        Location point = saved.toSysLocation();
        point.setProvider(provider);
        return point.isFromMockProvider() ? point : null;
    }

    private static IInterface listener(Object[] args, String descriptor) {
        if (args != null) for (Object arg : args) {
            if (!(arg instanceof IInterface)) continue;
            IInterface callback = (IInterface) arg;
            try {
                if (descriptor.equals(callback.asBinder().getInterfaceDescriptor())) return callback;
            } catch (android.os.RemoteException ignored) { /* A disconnected listener cannot receive updates. */ }
        }
        throw new UnsupportedOperationException("Unsupported location callback signature");
    }

    private static void register(IInterface callback, String provider) {
        IBinder key = callback.asBinder();
        Map<String, Runnable> tasks = LISTENERS.computeIfAbsent(key, unused -> new HashMap<>());
        Runnable task = new Runnable() {
            @Override public void run() {
                if (tasks.get(provider) != this || LISTENERS.get(key) != tasks) return;
                if (key.isBinderAlive() && deliver(callback, provider, false)) {
                    HANDLER.postDelayed(this, 2000);
                } else {
                    tasks.remove(provider);
                    if (tasks.isEmpty()) LISTENERS.remove(key);
                }
            }
        };
        Runnable previous = tasks.put(provider, task);
        if (previous != null) HANDLER.removeCallbacks(previous);
        HANDLER.post(task);
    }

    private static boolean deliver(IInterface callback, String provider, boolean single) {
        try {
            Location point = location(provider);
            if (!single && point == null) return false;
            for (Method method : callback.getClass().getMethods()) {
                if (single && method.getName().equals("onLocation") && method.getParameterCount() == 1) {
                    method.setAccessible(true);
                    method.invoke(callback, point);
                    return true;
                }
                if (!single && method.getName().equals("onLocationChanged") && method.getParameterCount() == 2) {
                    method.setAccessible(true);
                    method.invoke(callback, Collections.singletonList(point), null);
                    return true;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Do not log guest requests or coordinates.
        }
        return false;
    }
}
