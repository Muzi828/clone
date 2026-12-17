package top.niunaijun.blackbox;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.LocationRequest;
import android.os.Binder;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Base64;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.entity.AppConfig;

/** Explicit per-card routing. Missing or malformed state never authorizes a device fix. */
public final class GuestLocation {
    private static final String DESCRIPTOR = "android.location.ILocationManager";
    private static final List<String> PROVIDERS = List.of(
            LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER,
            LocationManager.PASSIVE_PROVIDER);
    private static volatile File directory;
    private static Context hostBase;
    private static LocationManager device;
    private static volatile Service bound;
    private static final ThreadLocal<Boolean> verifying = new ThreadLocal<>();
    private static final Set<String> reported = ConcurrentHashMap.newKeySet();

    /** One entry per category in the process. Never log coordinates, identifiers,
     * package names, callback objects, call stacks or the engine's self-tests. */
    private static void note(String category) {
        if (verifying.get() == null && reported.add(category))
            android.util.Log.i("CloneBoxRoute", category);
    }
    // In-memory sentinel only. No valid saved coordinate can equal this point.
    private static final Point SYSTEM = new Point(91, 181);
    private static final int SYSTEM_MARKER = 0x43425331; // CBS1, distinct from legacy 16-byte points

    private GuestLocation() {}

    /** Called in each process before the engine publishes any guest application. */
    public static synchronized void init(Context host) {
        if (!LabApplication.ID.equals(host.getPackageName())) throw new SecurityException();
        File path = host.getNoBackupFilesDir();
        if (directory == null) {
            hostBase = base(host);
            // Capture the component's own manager before binding a guest. Do not use the
            // application context's shared manager or expose this instance to the guest.
            try {
                Context owner = host.createConfigurationContext(new Configuration());
                if (LabApplication.ID.equals(owner.getOpPackageName()))
                    device = owner.getSystemService(LocationManager.class);
            } catch (RuntimeException unavailable) { device = null; }
            directory = path;
        } else if (!directory.equals(path)) {
            throw new SecurityException();
        }
    }

    private static File file(String pkg, int user) {
        if (directory == null || pkg == null || pkg.isEmpty() || user < 0 ||
                LabApplication.ID.equals(pkg)) throw new IllegalArgumentException();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((user + ":" + pkg).getBytes(StandardCharsets.UTF_8));
            String key = Base64.encodeToString(digest, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            return new File(directory, "guest-location-" + key);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Point(double lat, double lon) {
        boolean valid() { return Math.abs(lat) <= 90 && Math.abs(lon) <= 180; }
    }

    public static void save(Context host, String pkg, int user, double lat, double lon) {
        if (!configure(host, pkg, user, false, lat, lon)) throw new IllegalStateException();
    }

    static boolean configure(Context host, String pkg, int user, boolean system, double lat, double lon) {
        init(host);
        Point route = system ? SYSTEM : new Point(lat, lon);
        if (!system && !route.valid()) throw new IllegalArgumentException();
        File dest = file(pkg, user);
        if (route.equals(read(dest))) return true;
        try {
            File tmp = File.createTempFile("guest-location-", ".tmp", directory);
            try {
                try (FileOutputStream stream = new FileOutputStream(tmp);
                     DataOutputStream out = new DataOutputStream(stream)) {
                    if (system) out.writeInt(SYSTEM_MARKER);
                    else {
                        out.writeDouble(lat);
                        out.writeDouble(lon);
                    }
                    out.flush();
                    stream.getFD().sync();
                }
                // Readers in other processes see either complete pair, never mixed values.
                Os.rename(tmp.getPath(), dest.getPath());
                return route.equals(read(dest));
            } finally {
                tmp.delete();
            }
        } catch (IOException | ErrnoException e) {
            throw new IllegalStateException("Unable to save the test point", e);
        }
    }

    public static void remove(String pkg, int user) {
        try {
            Files.deleteIfExists(file(pkg, user).toPath());
        } catch (IOException e) {
            throw new IllegalStateException("Unable to remove the test point", e);
        }
    }

    static boolean configured(String pkg, int user) { return read(file(pkg, user)) != null; }
    static boolean system(String pkg, int user) { return read(file(pkg, user)) == SYSTEM; }

    /** Nearby radios are another source of device location. Never expose a
     * scan, cell or access point to a card configured with a fixed point. */
    public static boolean limitRadioLocation() {
        if (!BlackBoxCore.get().isBlackProcess()) return false;
        Service service = bound;
        return service == null || !service.deviceAllowed();
    }

    private static Point read(File file) {
        try (FileInputStream stream = new FileInputStream(file);
             DataInputStream in = new DataInputStream(stream)) {
            long size = stream.getChannel().size();
            if (size == 4 && in.readInt() == SYSTEM_MARKER) return SYSTEM;
            if (size != 16) return null;
            Point point = new Point(in.readDouble(), in.readDouble());
            return point.valid() && in.read() == -1 ? point : null;
        } catch (IOException | SecurityException ignored) {
            return null;
        }
    }

    private static Context base(Context context) {
        for (int i = 0; i < 16 && context instanceof ContextWrapper wrapper; i++) {
            context = wrapper.getBaseContext();
        }
        return context;
    }

    private static Field field(String name) throws ReflectiveOperationException {
        Field field = LocationManager.class.getDeclaredField(name);
        if (Modifier.isStatic(field.getModifiers())) throw new SecurityException();
        field.setAccessible(true);
        return field;
    }

    private static Context guestBase(Context guest, String pkg) {
        Context impl = base(guest);
        if (impl == null || impl == hostBase || !"android.app.ContextImpl".equals(impl.getClass().getName())
                || !pkg.equals(impl.getApplicationInfo().packageName)) throw new SecurityException();
        return impl;
    }

    private static LocationManager manager(Context guest, String pkg) throws ReflectiveOperationException {
        Context impl = guestBase(guest, pkg);
        LocationManager manager = impl.getSystemService(LocationManager.class);
        // A manager shared with a different context must never be patched.
        if (manager == null || base((Context) field("mContext").get(manager)) != impl) {
            throw new SecurityException();
        }
        return manager;
    }

    private static Service local(Object value) {
        if (value != null && Proxy.isProxyClass(value.getClass())
                && Proxy.getInvocationHandler(value) instanceof Service service) return service;
        return null;
    }

    private static boolean isGuest(String pkg, int user) {
        if (!BlackBoxCore.get().isBlackProcess()) return false;
        AppConfig app = BActivityThread.getAppConfig();
        return app != null && user == app.userId && pkg.equals(app.packageName);
    }

    private record Declaration(int level, boolean background) {}
    private static Declaration declaresLocation(String pkg, int user) {
        PackageInfo info = BlackBoxCore.getBPackageManager().getPackageInfo(pkg, PackageManager.GET_PERMISSIONS, user);
        if (info == null || !pkg.equals(info.packageName) || info.requestedPermissions == null)
            return new Declaration(0, false);
        int access = 0;
        boolean background = false;
        for (String permission : info.requestedPermissions) {
            if (android.Manifest.permission.ACCESS_FINE_LOCATION.equals(permission)) access = 2;
            if (android.Manifest.permission.ACCESS_COARSE_LOCATION.equals(permission)) access = Math.max(1, access);
            if (android.Manifest.permission.ACCESS_BACKGROUND_LOCATION.equals(permission)) background = true;
        }
        return new Declaration(access, background);
    }

    // Contexts created by Android after attach (including Service and configuration
    // contexts) get their own LocationManager. Give them the same local endpoint.
    private static synchronized Service bind(File source, String pkg, int user, Class<?> api) {
        if (!isGuest(pkg, user) || !DESCRIPTOR.equals(api.getName())) throw new SecurityException();
        if (bound == null) bound = new Service(source, pkg, user, api);
        if (!bound.belongsTo(source, pkg, user)) throw new SecurityException();
        Map<String, IBinder> cache = BRServiceManager.get().sCache();
        if (cache == null) throw new IllegalStateException();
        if (cache.get(Context.LOCATION_SERVICE) != bound.binder) {
            cache.put(Context.LOCATION_SERVICE, bound.binder);
        }
        if (cache.get(Context.LOCATION_SERVICE) != bound.binder) throw new IllegalStateException();
        return bound;
    }

    public static boolean install(Context guest, String pkg, int user) {
        try {
            File source = file(pkg, user);
            guestBase(guest, pkg);
            Field field = field("mService");
            Service service = bind(source, pkg, user, field.getType());
            LocationManager manager = manager(guest, pkg);
            synchronized (manager) {
                Service current = local(field.get(manager));
                if (current != null) return current == service;
                // Repair a manager cached by this guest before the bind.
                field.set(manager, service.endpoint);
                return local(field.get(manager)) == service;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    public static boolean verify(Context guest, String pkg, int user) {
        try {
            verifying.set(Boolean.TRUE);
            File source = file(pkg, user);
            Point expected = read(source);
            if (expected == null) return false;
            String policy = (expected == SYSTEM ? "system" : "fixed")
                    + (GuestAccess.location(pkg, user) ? "-enabled" : "-off")
                    + (GuestAccess.background(pkg, user) ? "-background" : "-foreground");
            if (reported.add(policy)) android.util.Log.i("CloneBoxRoute", policy);
            LocationManager manager = manager(guest, pkg);
            synchronized (manager) {
                Field field = field("mService");
                Service service = local(field.get(manager));
                if (service == null || !isGuest(pkg, user) || !service.belongsTo(source, pkg, user)
                        || guest.getSystemService(LocationManager.class) != manager) return false;
                // Check a fresh manager before reading any fix. A device that
                // bypasses the local Binder must fail guest startup instead.
                Context fresh = guest.createConfigurationContext(new Configuration());
                if (field.get(manager(fresh, pkg)) != service.endpoint) return false;
                // Launching a card must never request the phone's location.
                if (expected == SYSTEM) return true;
                // A settings change can race an Activity resume in another process.
                // Retry a mixed sample rather than treating it as a broken manager.
                for (int attempt = 0; attempt < 3; attempt++) {
                    boolean enabled = service.allowed();
                    boolean valid = true;
                    for (String provider : PROVIDERS) {
                        Location fix = manager.getLastKnownLocation(provider);
                        if (!enabled) {
                            valid &= fix == null;
                        } else if (fix == null || !fix.isMock() || !provider.equals(fix.getProvider())
                                || fix.getLatitude() != service.coordinate(expected.lat)
                                || fix.getLongitude() != service.coordinate(expected.lon)) {
                            valid = false;
                        }
                    }
                    if (enabled == service.allowed()) {
                        String kind = !valid ? "check-invalid" : enabled ? "check-ready" : "check-denied";
                        if (reported.add(kind)) android.util.Log.i("CloneBoxRoute", kind);
                        return valid;
                    }
                }
                return false;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        } finally {
            verifying.remove();
        }
    }

    static void visible(String pkg, int user, boolean started) {
        Service service = bound;
        if (service == null || service.user != user || !service.pkg.equals(pkg)) return;
        if (started) {
            service.visible++;
            service.dispatch.post(service::restoreListeners);
        } else if (service.visible > 0 && --service.visible == 0 && !service.backgroundAllowed())
            service.dispatch.post(() -> {
                if (service.visible == 0 && !service.backgroundAllowed()) service.stopDevice();
            });
    }

    private static final class Service implements InvocationHandler {
        private static final String CALLBACK = "android.location.ILocationCallback";
        private static final String LISTENER = "android.location.ILocationListener";
        private final File source;
        private final String pkg;
        private final int user;
        private final Declaration declared;
        private volatile int visible;
        private final Map<Key, LocationListener> listeners = new HashMap<>();
        private final Map<Key, Subscription> requests = new HashMap<>();
        private static final class Subscription {
            final IInterface target;
            final LocationRequest request;
            final long start = SystemClock.elapsedRealtime();
            int remaining;
            Subscription(IInterface target, LocationRequest request) {
                this.target = target;
                this.request = request;
                remaining = request.getMaxUpdates();
            }
        }
        private final Set<CancellationSignal> pending = new HashSet<>();
        private final Binder binder = new Binder();
        private final IInterface endpoint;
        private final Handler dispatch;
        private record Key(IBinder binder, String provider) {}
        // A single transport may subscribe to several providers. All requests,
        // cancellation and delivery run in order on this process's location queue.
        private final Map<Key, Runnable> updates = new HashMap<>();

        Service(File source, String pkg, int user, Class<?> api) {
            this.source = source;
            this.pkg = pkg;
            this.user = user;
            declared = declaresLocation(pkg, user);
            endpoint = (IInterface) Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api}, this);
            binder.attachInterface(endpoint, DESCRIPTOR);
            // A slow Activity or Service.onCreate must not delay a fix. The Android
            // listener transport forwards it to the caller's own Executor/Looper.
            HandlerThread worker = new HandlerThread("clone-location");
            worker.start();
            dispatch = new Handler(worker.getLooper());
        }

        private boolean belongsTo(File file, String pkg, int user) {
            return this.user == user && this.pkg.equals(pkg) && source.equals(file);
        }

        private boolean granted(String permission) {
            try {
                return hostBase.getPackageManager().checkPermission(permission, LabApplication.ID)
                        == PackageManager.PERMISSION_GRANTED;
            } catch (RuntimeException unreadable) {
                return false;
            }
        }

        private boolean allowed() {
            if (declared.level == 0 || !isGuest(pkg, user) || !GuestAccess.location(pkg, user)) return false;
            if (BuildConfig.DEBUG && read(source) != SYSTEM) return true;
            if (visible <= 0 && !backgroundAllowed()) return false;
            return granted(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                    || (declared.level == 2 && granted(android.Manifest.permission.ACCESS_FINE_LOCATION));
        }

        private boolean backgroundAllowed() {
            return declared.background && GuestAccess.background(pkg, user)
                    && granted(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION);
        }

        private boolean precise() {
            return declared.level == 2 && (BuildConfig.DEBUG || granted(android.Manifest.permission.ACCESS_FINE_LOCATION));
        }

        private double coordinate(double value) {
            return precise() ? value : Math.rint(value * 50) / 50;
        }

        private Point activePoint() { return allowed() ? read(source) : null; }

        private boolean deviceAllowed() {
            return device != null && activePoint() == SYSTEM;
        }

        private boolean enabled(String provider) {
            if (provider == null || !PROVIDERS.contains(provider)) return false;
            Point route = activePoint();
            if (route != SYSTEM) return route != null;
            // isLocationEnabled() can query this process's local Binder recursively.
            try { return device != null && device.isProviderEnabled(provider); }
            catch (RuntimeException unavailable) { return false; }
        }

        private Location deviceFix(Location value) {
            if (value == null || !deviceAllowed()) return null;
            if (precise()) return new Location(value);
            // The component may have fine location while a particular app only
            // declared coarse. Do not copy provider metadata, altitude or extras.
            Location result = new Location(value.getProvider());
            result.setLatitude(Math.rint(value.getLatitude() * 50) / 50);
            result.setLongitude(Math.rint(value.getLongitude() * 50) / 50);
            result.setAccuracy(Math.max(value.getAccuracy(), 2500f));
            result.setTime(value.getTime());
            result.setElapsedRealtimeNanos(value.getElapsedRealtimeNanos());
            result.setMock(value.isMock());
            return result;
        }

        private Location fix(String provider) {
            if (provider == null || !PROVIDERS.contains(provider)) return null;
            Point point = activePoint();
            if (point == null) return null;
            if (point == SYSTEM) {
                if (!deviceAllowed() || !enabled(provider)) return null;
                try { return deviceFix(device.getLastKnownLocation(provider)); }
                catch (RuntimeException unavailable) { return null; }
            }
            return fixedFix(provider, point);
        }

        // Never re-select the route mid-delivery. In particular, a queued fixed
        // request cannot fall through to a real fix as a card is being edited.
        private Location fixedFix(String provider, Point point) {
            if (point == null || point == SYSTEM || !point.equals(activePoint())) return null;
            boolean fine = precise();
            Location location = new Location(provider);
            location.setLatitude(fine ? point.lat : Math.rint(point.lat * 50) / 50);
            location.setLongitude(fine ? point.lon : Math.rint(point.lon * 50) / 50);
            location.setAccuracy(fine ? 5f : 2500f);
            location.setTime(System.currentTimeMillis());
            location.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            location.setMock(true);
            return location.isMock() && point.equals(activePoint()) && (!fine || precise()) ? location : null;
        }

        private void current(IInterface callback, String provider, Point requested) {
            if (requested == null || !requested.equals(activePoint()) || !enabled(provider)) {
                deliver(callback, null, true);
                return;
            }
            if (requested != SYSTEM) { deliver(callback, fixedFix(provider, requested), true); return; }
            if (!deviceAllowed()) { deliver(callback, null, true); return; }
            CancellationSignal signal = new CancellationSignal();
            pending.add(signal);
            try {
                device.getCurrentLocation(provider, signal, dispatch::post, value -> {
                    if (pending.remove(signal)) deliver(callback, deviceFix(value), true);
                });
            } catch (RuntimeException unavailable) {
                pending.remove(signal);
                deliver(callback, null, true);
            }
        }

        private void stopListener(Key key) {
            LocationListener listener = listeners.remove(key);
            if (listener == null) return;
            try { device.removeUpdates(listener); }
            catch (RuntimeException ignored) { }
        }

        private void stopDevice() {
            for (Key key : new ArrayList<>(listeners.keySet())) stopListener(key);
            for (CancellationSignal signal : pending) {
                try { signal.cancel(); }
                catch (RuntimeException ignored) { }
            }
            pending.clear();
        }

        private void restoreListeners() {
            for (Key key : new ArrayList<>(requests.keySet())) {
                if (!listeners.containsKey(key)) listen(key, requests.get(key));
            }
        }

        private void listen(Key key, Subscription sub) {
            if (sub == null) return;
            LocationRequest request = sub.request;
            long duration = request.getDurationMillis() - (SystemClock.elapsedRealtime() - sub.start);
            if (duration <= 0 || !key.binder.isBinderAlive()) { requests.remove(key); return; }
            if (!deviceAllowed() || !enabled(key.provider)) return;
            LocationListener listener = new LocationListener() {
                @Override public void onLocationChanged(Location value) {
                    if (listeners.get(key) != this) return;
                    if (!key.binder.isBinderAlive() || !deliver(sub.target, deviceFix(value), false)
                            || --sub.remaining <= 0) {
                        stopListener(key);
                        requests.remove(key, sub);
                    }
                }
            };
            listeners.put(key, listener);
            try {
                LocationRequest safe = new LocationRequest.Builder(Math.max(1000, request.getIntervalMillis()))
                        .setMinUpdateIntervalMillis(Math.max(1000, request.getMinUpdateIntervalMillis()))
                        .setMinUpdateDistanceMeters(request.getMinUpdateDistanceMeters())
                        .setMaxUpdates(sub.remaining).setDurationMillis(duration).build();
                device.requestLocationUpdates(key.provider, safe, dispatch::post, listener);
            } catch (RuntimeException unavailable) { stopListener(key); }
        }

        @Override public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            String provider = args != null && args.length > 0 && args[0] instanceof String p ? p : null;
            switch (name) {
                case "asBinder": return binder;
                case "equals": return proxy == args[0];
                case "hashCode": return System.identityHashCode(proxy);
                case "toString": return "GuestLocation";
                case "getProviders", "getAllProviders": {
                    LocationDiagnostics.observe(LocationDiagnostics.Source.PROVIDER);
                    note("providers-list");
                    List<String> providers = new ArrayList<>();
                    for (String p : PROVIDERS) if (enabled(p)) providers.add(p);
                    return providers;
                }
                case "getBestProvider":
                    note("providers-best");
                    for (String p : PROVIDERS) if (enabled(p)) return p;
                    return null;
                case "getProviderProperties":
                    note("providers-properties");
                    if (provider == null || !PROVIDERS.contains(provider)) return null;
                    // Hardware capabilities contain no coordinates. Some clients
                    // query these before deciding whether to request a GPS fix.
                    if (device != null) {
                        try { return device.getProviderProperties(provider); }
                        catch (RuntimeException unavailable) { return null; }
                    }
                    return null;
                case "isLocationEnabled", "isLocationEnabledForUser":
                    LocationDiagnostics.observe(LocationDiagnostics.Source.MANAGER);
                    note("providers-switch");
                    for (String p : PROVIDERS) if (enabled(p)) return true;
                    return false;
                case "hasProvider", "isProviderEnabled", "isProviderEnabledForUser":
                    LocationDiagnostics.observe(LocationDiagnostics.Source.PROVIDER);
                    boolean available = enabled(provider);
                    note(available ? "providers-enabled" : "providers-disabled");
                    return available;
                case "getLastKnownLocation", "getLastLocation": {
                    Location cached = fix(provider);
                    if (verifying.get() == null) {
                        String kind = cached == null ? "cache-empty" : activePoint() == SYSTEM ? "cache-system" : "cache-fixed";
                        note(kind);
                        LocationDiagnostics.send(LocationDiagnostics.observe(LocationDiagnostics.Source.CACHE), kind);
                    }
                    return cached;
                }
                case "getCurrentLocation": {
                    LocationDiagnostics.observe(LocationDiagnostics.Source.CURRENT);
                    note("single-request");
                    IInterface callback = transport(method, args, CALLBACK);
                    // Both request time and delivery time must allow the point.
                    Point requested = activePoint();
                    dispatch.post(() -> current(callback, provider, requested));
                    return null;
                }
                case "registerLocationListener": {
                    String sdk = LocationDiagnostics.observe(LocationDiagnostics.Source.LISTENER);
                    Point requested = activePoint();
                    String kind = requested == null ? "listener-denied" : provider != null && PROVIDERS.contains(provider)
                            ? "listener-register" : "listener-unsupported";
                    note(kind);
                    LocationDiagnostics.send(sdk, kind);
                    if (requested != null && provider != null && PROVIDERS.contains(provider)) {
                        LocationDiagnostics.send(sdk, provider);
                        IInterface listener = transport(method, args, LISTENER);
                        for (Object arg : args) {
                            if (arg instanceof LocationRequest request) {
                                dispatch.post(() -> register(listener, provider, request, sdk, requested));
                                break;
                            }
                        }
                    }
                    break;
                }
                case "unregisterLocationListener": {
                    LocationDiagnostics.observe(LocationDiagnostics.Source.REMOVED);
                    IBinder binder = transport(method, args, LISTENER).asBinder();
                    dispatch.post(() -> {
                        requests.keySet().removeIf(key -> binder.equals(key.binder));
                        for (Key key : new ArrayList<>(listeners.keySet()))
                            if (binder.equals(key.binder)) stopListener(key);
                        updates.entrySet().removeIf(entry -> {
                            if (!entry.getKey().binder.equals(binder)) return false;
                            dispatch.removeCallbacks(entry.getValue());
                            return true;
                        });
                    });
                    break;
                }
                case "registerLocationPendingIntent":
                    note("pending-intent-request");
                    throw new UnsupportedOperationException("Background location unavailable");
                case "addGnssMeasurementsListener":
                    LocationDiagnostics.observe(LocationDiagnostics.Source.GNSS);
                    break;
                case "registerGnssStatusCallback":
                    LocationDiagnostics.observe(LocationDiagnostics.Source.STATUS);
                    break;
                case "sendExtraCommand":
                    LocationDiagnostics.observe(LocationDiagnostics.Source.COMMAND);
                    // No hardware commands are forwarded to the phone.
                    break;
                default:
                    note("providers-other");
                    if (name.startsWith("set") || name.contains("TestProvider")
                            || name.equals("injectLocation")) {
                        throw new SecurityException("Guest location is read-only");
                    }
            }
            // Unknown APIs cannot reach the platform service.
            Class<?> type = method.getReturnType();
            if (type == List.class) return List.of();
            if (type.isArray()) return Array.newInstance(type.getComponentType(), 0);
            return type.isPrimitive() && type != void.class ? Array.get(Array.newInstance(type, 1), 0) : null;
        }

        private static IInterface transport(Method method, Object[] args, String type) {
            Class<?>[] types = method.getParameterTypes();
            for (int i = 0; i < types.length; i++) {
                if (type.equals(types[i].getName()) && args[i] instanceof IInterface target) return target;
            }
            throw new UnsupportedOperationException("Unsupported location callback");
        }

        private void register(IInterface listener, String provider, LocationRequest request, String sdk, Point route) {
            Key key = new Key(listener.asBinder(), provider);
            if (!route.equals(activePoint())) return;
            if (route == SYSTEM) {
                stopListener(key);
                Subscription sub = new Subscription(listener, request);
                requests.put(key, sub);
                listen(key, sub);
                return;
            }
            long start = SystemClock.elapsedRealtime();
            LocationDiagnostics.send(sdk, "queued");
            long duration = request.getDurationMillis();
            long interval = Math.max(1000, request.getIntervalMillis());
            Runnable task = new Runnable() {
                int remaining = request.getMaxUpdates();

                @Override public void run() {
                    if (updates.get(key) != this) return;
                    long elapsed = SystemClock.elapsedRealtime() - start;
                    if (elapsed >= duration || !key.binder.isBinderAlive() || !route.equals(read(source))) {
                        updates.remove(key);
                        return;
                    }
                    // Keep the original subscription and its deadline while disabled.
                    // A skipped tick must neither emit a cached fix nor consume a quota.
                    Location point = fixedFix(provider, route);
                    if (point != null) {
                        boolean delivered = deliver(listener, point, false, sdk, remaining < request.getMaxUpdates());
                        LocationDiagnostics.send(sdk, delivered ? "callback-fixed" : "disconnected");
                        if (!delivered || --remaining <= 0) {
                            updates.remove(key);
                            return;
                        }
                    }
                    if (interval < duration - elapsed) dispatch.postDelayed(this, interval);
                    else updates.remove(key);
                }
            };
            Runnable previous = updates.put(key, task);
            if (previous != null) dispatch.removeCallbacks(previous);
            dispatch.post(task);
        }

        private boolean deliver(IInterface target, Location point, boolean single) {
            return deliver(target, point, single, null, false);
        }

        private boolean deliver(IInterface target, Location point, boolean single, String sdk, boolean repeat) {
            if (!single && point == null) return false;
            try {
                Class<?> api = Class.forName(single ? CALLBACK : LISTENER);
                for (Method method : api.getMethods()) {
                    if (single && method.getName().equals("onLocation") && method.getParameterCount() == 1) {
                        method.invoke(target, point);
                        note(point == null ? "single-empty" : activePoint() == SYSTEM ? "single-system" : "single-fixed");
                        return true;
                    }
                    if (!single && method.getName().equals("onLocationChanged") && method.getParameterCount() == 2) {
                        method.invoke(target, LocationDiagnostics.batch(point, sdk, repeat), null);
                        note(activePoint() == SYSTEM ? "listener-system" : "listener-fixed");
                        return true;
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                note("client-disconnected");
            }
            return false;
        }
    }
}
