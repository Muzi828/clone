package top.niunaijun.blackbox;

import android.content.ComponentName;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.util.Log;
import java.util.AbstractList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** A bounded diagnostic for compatibility tests. No caller names, Intent data,
 * class names, stack traces, network identifiers or locations reach the log. */
public final class LocationDiagnostics {
    private static final Set<String> events = ConcurrentHashMap.newKeySet();
    private static final String[] STAGES = {"unavailable", "created", "unbound", "bound", "started", "requested"};
    private LocationDiagnostics() {}
    public static final int ROUTE_EVENT = android.os.IBinder.FIRST_CALL_TRANSACTION + 84;
    private static final String[] VENDORS = {"unknown", "amap", "baidu", "tencent", "gms", "route"};
    private static final String[] EVENTS = {"unavailable", "created", "unbound", "bound", "started", "requested",
            "permission", "wifi", "cells", "manager", "attach", "resumed", "cache", "current", "listener",
            "application", "started-ui", "resumed-ui", "gnss", "command", "status",
            "queued", "disconnected", "removed", "gps", "passive", "network", "fused",
            "provider", "callback-fixed", "read-fixed", "read-again",
            "cache-empty", "cache-fixed", "cache-system", "listener-register", "listener-denied",
            "listener-unsupported"};

    // Mirror only enumerated events to the engine process so the UI process's
    // logging settings cannot cause a false negative during compatibility tests.
    public static void received(int vendor, int reason) {
        if (!BuildConfig.ROUTE_DIAGNOSTICS) return;
        if (vendor < 0 || vendor >= VENDORS.length || reason < 0 || reason >= EVENTS.length) return;
        Log.i("CloneBoxEngine", VENDORS[vendor] + "-" + EVENTS[reason]);
    }

    static void send(String provider, String kind) {
        if (!BuildConfig.ROUTE_DIAGNOSTICS) return;
        int vendor = java.util.Arrays.asList(VENDORS).indexOf(provider);
        int reason = java.util.Arrays.asList(EVENTS).indexOf(kind);
        if (vendor < 0 || reason < 0) return;
        String event = provider + "-" + kind;
        if (!events.add(event)) return;
        Log.i("CloneBoxRoute", event);
        android.os.Parcel p = android.os.Parcel.obtain();
        android.os.Parcel reply = android.os.Parcel.obtain();
        try {
            var config = top.niunaijun.blackbox.app.BActivityThread.getAppConfig();
            if (config == null || config.token == null) return;
            p.writeInt(vendor);
            p.writeInt(reason);
            if (config.token.transact(ROUTE_EVENT, p, reply, 0)) reply.readException();
        } catch (android.os.RemoteException | RuntimeException ignored) {
            // Observations must not affect the guest.
        } finally { p.recycle(); reply.recycle(); }
    }

    private static void report(String name, int stage) {
        if (!BuildConfig.ROUTE_DIAGNOSTICS) return;
        if (name == null || stage < 0 || stage >= STAGES.length) return;
        String vendor = switch (name) {
            case "com.amap.api.location.APSService" -> "amap";
            case "com.baidu.location.f" -> "baidu";
            case "com.tencent.map.geolocation.s" -> "tencent";
            default -> null;
        };
        if (vendor == null) return;
        send(vendor, STAGES[stage]);
    }

    public static void request(ComponentName name) {
        if (name != null) report(name.getClassName(), 5);
    }

    public static void service(ServiceInfo service, int stage) {
        if (service != null) report(service.name, stage);
    }

    // Attribute a small sample of platform accesses to public SDK namespaces.
    // Do not retain frames, method names, arguments or return values.
    private static final java.util.concurrent.atomic.AtomicInteger remaining =
            new java.util.concurrent.atomic.AtomicInteger(100);
    public enum Source { WIFI, CELLS, MANAGER, PERMISSION, PROVIDER, CACHE, CURRENT, LISTENER, REMOVED, GNSS, STATUS, COMMAND }
    public static String observe(Source source) {
        if (!BuildConfig.ROUTE_DIAGNOSTICS) return "unknown";
        if (remaining.get() <= 0 || remaining.getAndDecrement() <= 0) return "unknown";
        String provider = "unknown";
        for (StackTraceElement f : Thread.currentThread().getStackTrace()) {
            String c = f.getClassName();
            if (c.startsWith("com.amap.") || c.startsWith("com.autonavi.")) {
                provider = "amap"; break;
            } else if (c.startsWith("com.tencent.map.geolocation.") || c.startsWith("com.tencent.tencentmap.")
                    || c.startsWith("com.tencent.mapsdk.") || c.startsWith("com.tencent.map.lib.")) {
                provider = "tencent"; break;
            } else if (c.startsWith("com.baidu.location.") || c.startsWith("com.baidu.mapapi.")) {
                provider = "baidu"; break;
            } else if (c.startsWith("com.google.android.gms.location.")) {
                provider = "gms"; break;
            }
        }
        send(provider, source.name().toLowerCase(java.util.Locale.ROOT));
        return provider;
    }

    // A transport may return before the receiving Looper dispatches the list.
    // Count only whether the immutable batch was read. Never retain a Location
    // beyond the lifetime of the batch or sample its contents.
    static List<Location> batch(Location value, String sdk, boolean repeat) {
        if (!BuildConfig.ROUTE_DIAGNOSTICS || sdk == null) return List.of(value);
        return new AbstractList<>() {
            @Override public int size() { return 1; }
            @Override public Location get(int index) {
                if (index != 0) throw new IndexOutOfBoundsException();
                send(sdk, repeat ? "read-again" : "read-fixed");
                return value;
            }
        };
    }
}
