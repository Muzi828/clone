package top.niunaijun.blackbox;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.provider.Settings;
import android.system.Os;
import android.util.Base64;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.entity.AppConfig;

/** One writer (the component UI), multiple guest and service processes.
 * Publish one complete byte at a time without cross-process preference caches. */
public final class GuestAccess {
    // Bit 8 was used by an earlier build for foreground access. Never promote it.
    static final int LOCATION = 1, NOTIFY = 2, APPS = 4, BACKGROUND = 16;
    private static final int MASK = LOCATION | NOTIFY | APPS | BACKGROUND;
    static final String MIUI_LIST = "com.android.permission.GET_INSTALLED_APPS";
    static final String MIUI_EDITOR = "miui.intent.action.APP_PERM_EDITOR";
    private static volatile File directory;
    private static volatile Context host;
    private static boolean miuiList;
    private GuestAccess() {}

    /** Android's process-local permission caches use the Android UID and package,
     * neither of which changes when this card's own switch changes. Keep the
     * platform checks, but ask for their current result in the guest process. */
    static void useLiveChecks() {
        if (!BlackBoxCore.get().isBlackProcess()) return;
        for (String method : new String[]{"disablePermissionCache", "disablePackageNamePermissionCache"}) {
            try {
                java.lang.reflect.Method local = Class.forName("android.permission.PermissionManager")
                        .getDeclaredMethod(method);
                local.setAccessible(true);
                local.invoke(null);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                // Delivery checks the per-card switch independently on every request.
            }
        }
    }

    static void init(Context context) {
        if (!LabApplication.ID.equals(context.getPackageName())) throw new SecurityException();
        directory = context.getNoBackupFilesDir();
        try {
            PermissionInfo info = context.getPackageManager().getPermissionInfo(MIUI_LIST, 0);
            miuiList = "com.lbe.security.miui".equals(info.packageName)
                    && info.getProtection() == PermissionInfo.PROTECTION_DANGEROUS;
        } catch (PackageManager.NameNotFoundException ignored) {
            miuiList = false;
        }
        host = context;
    }

    private static File file(String pkg, int user) {
        if (directory == null || user < 0 || pkg == null || pkg.isEmpty()
                || LabApplication.ID.equals(pkg)) throw new IllegalArgumentException();
        String key = Base64.encodeToString(pkg.getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        return new File(directory, "card-access-" + user + "-" + key);
    }

    private static int flags(String pkg, int user) {
        try {
            File path = file(pkg, user);
            if (!path.exists()) return LOCATION; // Location also requires the component's runtime grant.
            try (FileInputStream input = new FileInputStream(path)) {
                int value = input.read();
                return value >= 0 && value <= 31 && input.read() == -1 ? value & MASK : 0;
            }
        } catch (Exception unavailable) {
            return 0;
        }
    }

    static boolean enabled(String pkg, int user, int bit) { return (flags(pkg, user) & bit) != 0; }
    public static boolean location(String pkg, int user) { return enabled(pkg, user, LOCATION); }
    public static boolean background(String pkg, int user) {
        return (flags(pkg, user) & (LOCATION | BACKGROUND)) == (LOCATION | BACKGROUND);
    }
    public static void reflectGrants(android.content.pm.PackageInfo info) {
        AppConfig guest = BActivityThread.getAppConfig();
        if (guest == null || !info.packageName.equals(guest.packageName)
                || info.requestedPermissions == null || info.requestedPermissionsFlags == null) return;
        int granted = android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED;
        for (int i = 0; i < Math.min(info.requestedPermissions.length, info.requestedPermissionsFlags.length); i++) {
            String name = info.requestedPermissions[i];
            if (!Manifest.permission.ACCESS_BACKGROUND_LOCATION.equals(name)
                    && !Manifest.permission.ACCESS_FINE_LOCATION.equals(name)
                    && !Manifest.permission.ACCESS_COARSE_LOCATION.equals(name)
                    && !Manifest.permission.POST_NOTIFICATIONS.equals(name)) continue;
            info.requestedPermissionsFlags[i] &= ~granted;
            try {
                if (!BActivityThread.missingNetworkPermission(name)
                        && host.getPackageManager().checkPermission(name, LabApplication.ID)
                            == PackageManager.PERMISSION_GRANTED)
                    info.requestedPermissionsFlags[i] |= granted;
            } catch (RuntimeException unavailable) { /* Leave the flag clear. */ }
        }
    }
    public static boolean notifications(String pkg, int user) { return enabled(pkg, user, NOTIFY); }
    static boolean needsListPermission() { return miuiList; }
    static boolean listAllowed(Context context) {
        return context.checkSelfPermission(Manifest.permission.QUERY_ALL_PACKAGES) == PackageManager.PERMISSION_GRANTED
                && (!miuiList || context.checkSelfPermission(MIUI_LIST) == PackageManager.PERMISSION_GRANTED);
    }
    public static boolean apps(String pkg, int user) {
        if (!enabled(pkg, user, APPS) || host == null) return false;
        // Use package checks, not a recursive Context self check from the AMS hook.
        try {
            PackageManager pm = host.getPackageManager();
            return pm.checkPermission(Manifest.permission.QUERY_ALL_PACKAGES, LabApplication.ID)
                    == PackageManager.PERMISSION_GRANTED && (!miuiList ||
                    pm.checkPermission(MIUI_LIST, LabApplication.ID) == PackageManager.PERMISSION_GRANTED);
        } catch (RuntimeException unavailable) { return false; }
    }

    static synchronized boolean set(String pkg, int user, int bit, boolean enabled) {
        if (bit != LOCATION && bit != NOTIFY && bit != APPS && bit != BACKGROUND) return false;
        int old = flags(pkg, user);
        if (bit == BACKGROUND && enabled && (old & LOCATION) == 0) return false;
        int value = enabled ? old | bit : old & ~bit;
        if ((value & LOCATION) == 0) value &= ~BACKGROUND;
        File tmp = null;
        try {
            File dest = file(pkg, user);
            tmp = File.createTempFile("card-access-", ".tmp", directory);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(value);
                out.getFD().sync();
            }
            Os.rename(tmp.getAbsolutePath(), dest.getAbsolutePath());
            return flags(pkg, user) == value;
        } catch (Exception unavailable) {
            return false;
        } finally {
            if (tmp != null) tmp.delete();
        }
    }

    static synchronized void remove(String pkg, int user) throws java.io.IOException {
        java.nio.file.Files.deleteIfExists(file(pkg, user).toPath());
    }

    /** Only settings requests about this guest are handled here. Never forward
     * arbitrary extras, URI grants or flags into the component's private UI. */
    public static Intent settings(Intent request) {
        if (request == null || !BActivityThread.isThreadInit()) return null;
        AppConfig guest = BActivityThread.getAppConfig();
        if (guest == null || guest.packageName == null || guest.userId < 0) return null;
        String action = request.getAction();
        int section;
        if (Settings.ACTION_LOCATION_SOURCE_SETTINGS.equals(action)) section = LOCATION;
        else if (Settings.ACTION_APP_NOTIFICATION_SETTINGS.equals(action)
                || Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS.equals(action)) section = NOTIFY;
        else if (Settings.ACTION_APPLICATION_DETAILS_SETTINGS.equals(action)
                || MIUI_EDITOR.equals(action) || "android.intent.action.MANAGE_APP_PERMISSIONS".equals(action)) {
            section = MIUI_EDITOR.equals(action) ? APPS : 0;
        } else return null;
        String target = request.getData() != null && "package".equals(request.getScheme())
                ? request.getData().getSchemeSpecificPart() : null;
        for (String key : new String[]{Settings.EXTRA_APP_PACKAGE, Intent.EXTRA_PACKAGE_NAME,
                "extra_pkgname", "app_package"}) {
            if (target == null) target = request.getStringExtra(key);
        }
        if (target != null && !guest.packageName.equals(target) && !LabApplication.ID.equals(target)) return null;
        Intent result = AccessActivity.intent(guest.packageName, guest.userId, section);
        if ((request.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
            result.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return result;
    }
}
