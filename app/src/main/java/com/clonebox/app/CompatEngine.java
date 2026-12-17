package com.clonebox.app;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.provider.Settings;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** The signed companion receives a card's current position over private IPC only. */
final class CompatEngine {
    private static final String PACKAGE = "com.clonebox.compat";
    private static final String CONTROL = "com.clonebox.compat.permission.CONTROL";
    private static final ComponentName ENTRY = new ComponentName(
            PACKAGE, "top.niunaijun.blackbox.CompatActivity");
    private static final String MISSING = "请先安装或启用与分身空间配套的兼容组件。";
    private final Context context;

    CompatEngine(Context context) { this.context = context; }

    static boolean canClone(Context context, String pkg) {
        return pkg != null && !pkg.isEmpty() && !context.getPackageName().equals(pkg)
                && !"com.clonebox.app".equals(pkg) && !PACKAGE.equals(pkg)
                && !"com.clonebox.bbrlab".equals(pkg);
    }

    private int checkComponent(CloneRecord c) {
        if (!canClone(context, c.packageName))
            throw new IllegalStateException("无法为分身空间或引擎组件创建分身。");
        return verifiedUid();
    }

    private int verifiedUid() {
        PackageManager pm = context.getPackageManager();
        try {
            ActivityInfo entry = pm.getActivityInfo(ENTRY, 0);
            if (!PACKAGE.equals(entry.packageName) || !entry.enabled || !entry.exported
                    || entry.applicationInfo == null || !entry.applicationInfo.enabled)
                throw new IllegalStateException(MISSING);
            if (pm.checkSignatures(context.getPackageName(), PACKAGE) != PackageManager.SIGNATURE_MATCH)
                throw new IllegalStateException("兼容组件签名不匹配，请安装与分身空间同签名的版本。");
            if (!CONTROL.equals(entry.permission))
                throw new IllegalStateException("兼容组件权限不匹配，请更新组件后重试。");
            return entry.applicationInfo.uid;
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException(MISSING);
        }
    }

    String locationStatus() {
        try {
            verifiedUid();
            PackageManager pm = context.getPackageManager();
            boolean fine = pm.checkPermission(Manifest.permission.ACCESS_FINE_LOCATION, PACKAGE)
                    == PackageManager.PERMISSION_GRANTED;
            if (!fine && pm.checkPermission(Manifest.permission.ACCESS_COARSE_LOCATION, PACKAGE)
                    != PackageManager.PERMISSION_GRANTED) return "未授权";
            boolean background = pm.checkPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION, PACKAGE)
                    == PackageManager.PERMISSION_GRANTED;
            return (background ? "始终允许" : "仅前台") + (fine ? " · 精确" : " · 大致");
        } catch (RuntimeException unavailable) {
            return "组件不可用";
        }
    }

    Intent locationSettings() {
        verifiedUid();
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", PACKAGE, null));
    }

    int launch(CloneRecord requested) throws Exception {
        startFromApplication(prepare(requested, null));
        return 0;
    }

    Intent prepare(CloneRecord requested, LaunchTransitionView view) throws Exception {
        int uid = checkComponent(requested);
        if (view != null) view.stage(.32f, "正在读取分身配置");
        CloneRecord c = new CloneStore(context).bindCard(requested);
        if (view != null) view.stage(.64f, "正在加载应用");
        CompletableFuture<Bundle> reply = new CompletableFuture<>();
        if (!c.opened) {
            reply.thenAcceptAsync(result -> {
                if (result == null || !result.getBoolean("ok")) return;
                try { new CloneStore(context).markOpened(requested); }
                catch (Exception ignored) { /* A failed write leaves the first-launch animation enabled. */ }
            });
        }
        Intent entry = request(uid, c, "prepare", reply);
        if (c.opened) entry.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
        return entry;
    }

    void stop(CloneRecord c) {
        if (c.compatId == null) return;
        control(c, "stop");
    }

    void location(CloneRecord c) {
        // A card without an engine ID cannot be running. Its first prepare carries the mode.
        if (c.compatId != null) control(c, "location");
    }

    Intent settings(CloneRecord requested) throws Exception {
        int uid = checkComponent(requested);
        CloneRecord c = new CloneStore(context).bindCard(requested);
        return request(uid, c, "settings", new CompletableFuture<>());
    }

    void delete(CloneRecord c) {
        if (c.compatId == null) return;
        control(c, "delete");
    }

    private static Intent request(int uid, CloneRecord c, String method, CompletableFuture<Bundle> result) {
        Bundle args = new Bundle();
        args.putInt("version", 1);
        args.putString("package", c.packageName);
        args.putString("method", method);
        args.putString("card", c.compatId);
        if ("settings".equals(method) || "prepare".equals(method)) args.putString("name", c.name);
        if ("prepare".equals(method) || "settings".equals(method) || "location".equals(method)) {
            Coordinates point = c.point();
            if (point == null) {
                args.putBoolean("systemLocation", true);
            } else {
                args.putDouble("lat", point.latitude);
                args.putDouble("lon", point.longitude);
            }
        }
        // Only an opaque Binder crosses the activity manager. The verified
        // companion can read these arguments exactly once, then report its result.
        long expires = SystemClock.elapsedRealtime() + 30_000L;
        Bundle extras = new Bundle();
        extras.putBinder("request", new Binder() {
            private boolean read;

            @Override protected synchronized boolean onTransact(int code, Parcel data, Parcel reply,
                                                                int flags) throws RemoteException {
                if (code != IBinder.FIRST_CALL_TRANSACTION && code != IBinder.FIRST_CALL_TRANSACTION + 1)
                    return super.onTransact(code, data, reply, flags);
                if (reply == null || Binder.getCallingUid() != uid
                        || SystemClock.elapsedRealtime() >= expires || result.isDone())
                    throw new SecurityException("分身请求无效或已过期。");
                if (code == IBinder.FIRST_CALL_TRANSACTION) {
                    if (read) throw new SecurityException("分身请求已读取。");
                    read = true;
                    reply.writeNoException();
                    reply.writeBundle(args);
                    args.clear();
                } else {
                    if (!read) throw new SecurityException("分身请求尚未读取。");
                    Bundle response = data.readBundle(CompatEngine.class.getClassLoader());
                    result.complete(response);
                    reply.writeNoException();
                }
                return true;
            }
        });
        return new Intent().setComponent(ENTRY).addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY).putExtras(extras);
    }

    private void startFromApplication(Intent intent) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS));
        } catch (SecurityException denied) {
            throw new IllegalStateException("兼容组件拒绝访问，请检查分身空间和组件是否已配套安装。");
        } catch (RuntimeException unavailable) {
            throw new IllegalStateException("无法连接兼容组件，请检查组件是否可用。");
        }
    }

    // Called by the host's worker. Local removal must wait for a successful
    // companion response, and a timed-out request must not run later.
    private void control(CloneRecord c, String method) {
        int uid = checkComponent(c);
        CompletableFuture<Bundle> result = new CompletableFuture<>();
        Bundle reply;
        try {
            startFromApplication(request(uid, c, method, result));
            reply = result.get(20, TimeUnit.SECONDS);
        } catch (TimeoutException timeout) {
            throw new IllegalStateException("兼容组件响应超时，请稍后重试。");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("操作已中断，请重试。");
        } catch (ExecutionException failure) {
            throw new IllegalStateException("兼容组件未能完成操作，请稍后重试。");
        } finally {
            result.cancel(false);
        }
        if (reply == null) throw new IllegalStateException("兼容组件没有响应，请稍后重试。");
        if (!reply.getBoolean("ok")) {
            String message = reply.getString("error");
            throw new IllegalStateException(message == null || message.trim().isEmpty()
                    ? "兼容组件未能完成操作，请稍后重试。" : message);
        }
    }
}
