package com.clonebox.app;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.client.ipc.VirtualLocationManager;
import com.lody.virtual.client.ipc.VirtualStorageManager;
import com.lody.virtual.os.VUserInfo;
import com.lody.virtual.os.VUserManager;
import com.lody.virtual.remote.vloc.VLocation;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import com.lody.virtual.remote.InstalledAppInfo;

final class CloneEngine {
    private final Context context;
    private final CompatEngine compat;
    CloneEngine(Context context) {
        this.context = context.getApplicationContext();
        compat = new CompatEngine(this.context);
    }
    void ready() {
        EngineBootstrap.prepareHost(context);
        VirtualCore.get().waitForEngine();
    }
    CloneRecord create(ApplicationInfo app, String name) throws Exception {
        if (!CompatEngine.canClone(context, app.packageName))
            throw new IllegalStateException("无法为分身空间或引擎组件创建分身。");
        // Never silently install only a base APK and claim split-package support.
        if (app.splitSourceDirs != null && app.splitSourceDirs.length > 0)
            throw new IllegalStateException("此应用由多个 Split APK 组成，当前测试版尚未验证该安装方式，已停止创建。");
        boolean hasNative = false, compatible = false;
        // On a multi-ABI system the package manager may have installed the host
        // for a different ABI than the first hardware preference.
        String hostAbi = android.os.Build.SUPPORTED_64_BIT_ABIS[0];
        String libDir = context.getApplicationInfo().nativeLibraryDir;
        if (libDir != null) {
            String folder = new File(libDir).getName();
            if ("arm64".equals(folder)) hostAbi = "arm64-v8a";
            if ("x86_64".equals(folder)) hostAbi = "x86_64";
        }
        try (java.util.zip.ZipFile apk = new java.util.zip.ZipFile(app.sourceDir)) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = apk.entries();
            while (entries.hasMoreElements()) {
                String path = entries.nextElement().getName();
                if (path.startsWith("lib/") && path.endsWith(".so")) {
                    hasNative = true;
                    if (path.startsWith("lib/" + hostAbi + "/")) compatible = true;
                }
            }
        }
        if (hasNative && !compatible) throw new IllegalStateException("此 APK 不包含 " + hostAbi + " 本地库；当前仅支持 64 位应用。");
        // Reserve a card ID outside the legacy virtual-user range. The companion
        // installs the app on first launch with the card's current location mode.
        int id = 100000;
        for (CloneRecord existing : new CloneStore(context).read()) {
            if (existing.userId >= id) id = Math.addExact(existing.userId, 1);
        }
        CloneRecord record = new CloneRecord(id, app.packageName, name);
        record.legacy = false;
        return record;
    }
    /** Recover completed engine installs after process death; never delete an unknown space. */
    List<CloneRecord> recoverable() {
        ready(); List<CloneRecord> result = new ArrayList<>();
        List<VUserInfo> users = VUserManager.get().getUsers(true);
        if (users == null) throw new IllegalStateException("无法读取引擎空间列表，未更改已有记录。");
        for (VUserInfo user : users) {
            if (user.id <= 0) continue;
            List<InstalledAppInfo> apps = VirtualCore.get().getInstalledAppsAsUser(user.id, 0);
            if (apps == null) throw new IllegalStateException("无法读取空间 " + user.id + " 的应用，未自动清理。");
            for (InstalledAppInfo app : apps) {
                if (!CompatEngine.canClone(context, app.packageName)) continue;
                CloneRecord c = new CloneRecord(user.id, app.packageName,
                        user.name == null || user.name.trim().isEmpty() ? "恢复的分身 · " + user.id : user.name);
                VirtualLocationManager locations = VirtualLocationManager.get();
                if (locations.getMode(user.id, app.packageName) != VirtualLocationManager.MODE_CLOSE) {
                    VLocation point = locations.getLocation(user.id, app.packageName);
                    if (point == null) throw new IllegalStateException("旧空间的位置记录不完整，未自动切换为手机定位。");
                    Coordinates valid = new Coordinates(point.latitude, point.longitude);
                    c.latitude = valid.latitude; c.longitude = valid.longitude;
                }
                result.add(c);
            }
        }
        return result;
    }
    File space(CloneRecord c) { return new File(context.getFilesDir(), "spaces/" + c.userId); }
    File photos(CloneRecord c) { return new File(space(c), "Pictures"); }
    void configureStorage(CloneRecord c) {
        if (!photos(c).isDirectory() && !photos(c).mkdirs()) throw new IllegalStateException("无法建立独立相册。");
        VirtualStorageManager.get().setVirtualStorage(c.packageName, c.userId, space(c).getAbsolutePath());
        VirtualStorageManager.get().setVirtualStorageState(c.packageName, c.userId, true);
    }
    void location(CloneRecord c, Coordinates point) {
        if (point != null) {
            c.latitude = point.latitude; c.longitude = point.longitude;
        } else if (c.point() != null) {
            throw new IllegalStateException("请先确认清除已设地址。");
        }
        compat.location(c);
    }
    int launch(CloneRecord c) throws Exception {
        return compat.launch(c);
    }
    void stop(CloneRecord c) { compat.stop(c); }
    void delete(CloneRecord c) throws Exception {
        compat.delete(c);
        if (!c.legacy) return;
        ready();
        VActivityManager.get().killAppByPkg(c.packageName, c.userId);
        if (VirtualCore.get().isAppInstalledAsUser(c.userId, c.packageName)
                && !VirtualCore.get().uninstallPackageAsUser(c.packageName, c.userId))
            throw new IllegalStateException("引擎未能删除分身，保留记录以便重试。");
        if (VUserManager.get().getUserInfo(c.userId) != null && !VUserManager.get().removeUser(c.userId))
            throw new IllegalStateException("空间移除失败，保留记录以便重试。");
        erase(space(c), space(c).getCanonicalPath());
        com.lody.virtual.remote.InstalledAppInfo installed = VirtualCore.get().getInstalledAppInfo(c.packageName, 0);
        if (installed != null) {
            boolean usedByClone = false;
            for (int user : installed.getInstalledUsers()) if (user > 0) usedByClone = true;
            if (!usedByClone && !VirtualCore.get().uninstallPackage(c.packageName))
                throw new IllegalStateException("空间已删除，但应用模板清理失败，请重试。");
        }
    }
    private void erase(File file, String root) throws Exception {
        String path = file.getCanonicalPath();
        if (!path.equals(root) && !path.startsWith(root + File.separator)) throw new SecurityException("路径超出空间");
        File[] children = file.listFiles();
        if (children != null) for (File child : children) erase(child, root);
        if (file.exists() && !file.delete()) throw new java.io.IOException("无法删除 " + file.getName());
    }
}
