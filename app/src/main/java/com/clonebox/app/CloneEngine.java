package com.clonebox.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import com.lody.virtual.client.core.InstallStrategy;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.client.ipc.VirtualLocationManager;
import com.lody.virtual.client.ipc.VirtualStorageManager;
import com.lody.virtual.os.VUserInfo;
import com.lody.virtual.os.VUserManager;
import com.lody.virtual.remote.InstallResult;
import com.lody.virtual.remote.vloc.VLocation;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import com.lody.virtual.remote.InstalledAppInfo;

final class CloneEngine {
    private final Context context;
    CloneEngine(Context context) { this.context = context.getApplicationContext(); }
    void ready() {
        if (CloneApplication.engineError != null || !VirtualCore.get().isStartup())
            throw new IllegalStateException("引擎未启动，请打开诊断页查看错误。" + (CloneApplication.engineError == null ? "" : CloneApplication.engineError));
        VirtualCore.get().waitForEngine();
    }
    CloneRecord create(ApplicationInfo app, String name) throws Exception {
        ready();
        // Never silently install only a base APK and claim split-package support.
        if (app.splitSourceDirs != null && app.splitSourceDirs.length > 0)
            throw new IllegalStateException("此应用由多个 Split APK 组成，当前测试版尚未验证该安装方式，已停止创建。");
        boolean hasNative = false, compatible = false;
        String hostAbi = android.os.Build.SUPPORTED_64_BIT_ABIS[0];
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
        if (!VirtualCore.get().isAppInstalled(app.packageName)) {
            InstallResult result = VirtualCore.get().installPackage(app.sourceDir,
                    InstallStrategy.SKIP_DEX_OPT);
            if (result == null || !result.isSuccess)
                throw new IllegalStateException("引擎安装失败：" + (result == null ? "无响应" : result.error));
        }
        VUserInfo user = VUserManager.get().createUser(name, 0);
        if (user == null) throw new IllegalStateException("创建空间失败：请检查存储和引擎用户限制。");
        CloneRecord record = new CloneRecord(user.id, app.packageName, name);
        try {
            if (!VirtualCore.get().installPackageAsUser(user.id, app.packageName))
                throw new IllegalStateException("无法将应用安装到独立空间。");
            configureStorage(record);
            return record;
        } catch (Exception error) {
            try { delete(record); } catch (Exception cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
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
                CloneRecord c = new CloneRecord(user.id, app.packageName,
                        user.name == null || user.name.trim().isEmpty() ? "恢复的分身 · " + user.id : user.name);
                VirtualLocationManager locations = VirtualLocationManager.get();
                if (locations.getMode(user.id, app.packageName) == VirtualLocationManager.MODE_USE_SELF) {
                    VLocation point = locations.getLocation(user.id, app.packageName);
                    if (point != null) {
                        try {
                            Coordinates valid = new Coordinates(point.latitude, point.longitude);
                            c.latitude = valid.latitude; c.longitude = valid.longitude;
                        } catch (IllegalArgumentException ignored) { }
                    }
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
        ready();
        stop(c);
        VLocation location = new VLocation();
        location.latitude = point.latitude; location.longitude = point.longitude; location.accuracy = 5;
        VirtualLocationManager manager = VirtualLocationManager.get();
        manager.setLocation(c.userId, c.packageName, location);
        manager.setMode(c.userId, c.packageName, VirtualLocationManager.MODE_USE_SELF);
        VLocation saved = manager.getLocation(c.userId, c.packageName);
        if (saved == null || saved.latitude != point.latitude || saved.longitude != point.longitude
                || manager.getMode(c.userId, c.packageName) != VirtualLocationManager.MODE_USE_SELF)
            throw new IllegalStateException("定位配置未通过引擎读回校验。");
        c.latitude = point.latitude; c.longitude = point.longitude;
    }
    int launch(CloneRecord c) {
        ready();
        if (c.latitude == null || c.longitude == null) throw new IllegalStateException("请先为这个分身设置坐标。");
        if (!VirtualCore.get().isAppInstalledAsUser(c.userId, c.packageName))
            throw new IllegalStateException("分身已缺失，请删除本条记录后重新创建。");
        configureStorage(c);
        VirtualLocationManager manager = VirtualLocationManager.get();
        VLocation saved = manager.getLocation(c.userId, c.packageName);
        if (saved == null || saved.latitude != c.latitude || saved.longitude != c.longitude
                || manager.getMode(c.userId, c.packageName) != VirtualLocationManager.MODE_USE_SELF)
            location(c, new Coordinates(c.latitude, c.longitude));
        Intent intent = VirtualCore.get().getLaunchIntent(c.packageName, c.userId);
        if (intent == null) throw new IllegalStateException("没有可启动的入口，请检查应用兼容性。");
        return VActivityManager.get().startActivity(intent, c.userId);
    }
    void stop(CloneRecord c) { VActivityManager.get().killAppByPkg(c.packageName, c.userId); }
    void delete(CloneRecord c) throws Exception {
        ready(); stop(c);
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
