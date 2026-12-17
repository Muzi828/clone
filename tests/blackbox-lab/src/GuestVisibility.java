package top.niunaijun.blackbox;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.entity.AppConfig;

/** Guest enumeration only. Do not change visibility for the host or the package resolver. */
public final class GuestVisibility {
    private GuestVisibility() {}

    public static Object query(Object system, Method method, Object[] args) throws Throwable {
        if (!BlackBoxCore.get().isBlackProcess()) return platform(system, method, args);
        if ("queryIntentActivities".equals(method.getName()) && !enumerates(args)) {
            return platform(system, method, args);
        }

        // getUserId() alone would select user 0 while the process is still unbound.
        AppConfig guest = BActivityThread.getAppConfig();
        if (allowed(guest)) {
            // Preserve Android's actual calling UID, flags, filtering and return type.
            Object result = platform(system, method, args);
            if (allowed(guest)) return result;
        }
        return wrap(method.getReturnType(), ownEntries(guest, method.getName(), args));
    }

    private static boolean allowed(AppConfig guest) {
        try {
            return guest != null && guest.userId >= 0 && guest.packageName != null
                    && !guest.packageName.isEmpty() && guest == BActivityThread.getAppConfig()
                    && GuestAccess.apps(guest.packageName, guest.userId);
        } catch (Exception | LinkageError unavailable) {
            return false;
        }
    }

    private static Object platform(Object system, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(system, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private static boolean enumerates(Object[] args) {
        if (args == null || args.length == 0 || !(args[0] instanceof Intent intent)) return true;
        if (intent.getPackage() != null || intent.getComponent() != null) return false;
        if (intent.getSelector() != null) intent = intent.getSelector();
        if (intent.getPackage() != null || intent.getComponent() != null) return false;
        String action = intent.getAction();
        String type = args.length > 1 && args[1] instanceof String resolved ? resolved : intent.getType();
        // Keep targeted operations such as opening a URL or choosing a concrete media type.
        return action == null || action.isEmpty() || Intent.ACTION_MAIN.equals(action)
                || intent.hasCategory(Intent.CATEGORY_LAUNCHER) || intent.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                || "android.intent.action.ALL_APPS".equals(action) || "*/*".equals(type)
                || (Intent.ACTION_VIEW.equals(action) && intent.getData() == null && type == null);
    }

    private static List<?> ownEntries(AppConfig guest, String method, Object[] args) {
        if (guest == null || guest.userId < 0 || guest.packageName == null
                || guest.packageName.isEmpty() || guest != BActivityThread.getAppConfig()) return List.of();
        String pkg = guest.packageName;
        int user = guest.userId;
        try {
            var pm = BlackBoxCore.getBPackageManager().getServiceWithFallback();
            if (pm == null) return List.of();
            if ("queryIntentActivities".equals(method)) {
                if (args.length < 3 || !(args[0] instanceof Intent intent)) return List.of();
                Intent scoped = new Intent(intent.getSelector() == null ? intent : intent.getSelector());
                scoped.setSelector(null);
                scoped.setPackage(pkg);
                List<ResolveInfo> matches = pm.queryIntentActivities(
                        scoped, ((Number) args[2]).intValue(), (String) args[1], user);
                List<ResolveInfo> own = new ArrayList<>();
                if (matches != null) for (ResolveInfo item : matches) {
                    if (item != null && item.activityInfo != null && pkg.equals(item.activityInfo.packageName)) {
                        own.add(item);
                    }
                }
                return own;
            }
            int flags = ((Number) args[0]).intValue();
            if ("getInstalledApplications".equals(method)) {
                ApplicationInfo info = pm.getApplicationInfo(pkg, flags, user);
                if (info != null && pkg.equals(info.packageName)) return List.of(info);
            } else if ("getInstalledPackages".equals(method)) {
                PackageInfo info = pm.getPackageInfo(pkg, flags, user);
                if (info != null && pkg.equals(info.packageName)) return List.of(info);
            }
        } catch (Exception | LinkageError unavailable) {
            // Never retry a failed private lookup against the system inventory.
        }
        return List.of();
    }

    private static Object wrap(Class<?> returnType, List<?> entries) {
        // Older Android releases use ParceledListSlice. Newer releases can use typed lists.
        ArrayList<?> copy = new ArrayList<>(entries);
        if (returnType.isInstance(copy)) return copy;
        try {
            Constructor<?> constructor = returnType.getDeclaredConstructor(List.class);
            constructor.setAccessible(true);
            return constructor.newInstance(copy);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unsupported) {
            return null; // An unfamiliar framework result cannot justify exposing the system list.
        }
    }
}
