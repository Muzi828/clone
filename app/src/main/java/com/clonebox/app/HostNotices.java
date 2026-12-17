package com.clonebox.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Toast;

/** Local notices from the host. Each clone manages its own notification access separately. */
final class HostNotices {
    private static final String CHANNEL = "host_updates";
    private static final int REQUEST = 93;
    private static final int TEST = 1, CREATED = 2;

    private HostNotices() {}

    private static boolean granted(Context context) {
        return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }

    static boolean enabled(Context context) {
        try {
            if (!granted(context)) return false;
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null || !manager.areNotificationsEnabled()) return false;
            NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
            return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static void open(Activity activity) {
        if (!granted(activity)) {
            try {
                activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST);
                return;
            } catch (RuntimeException unavailable) { /* Fall back to the application settings. */ }
        }
        settings(activity);
    }

    private static void settings(Activity activity) {
        String pkg = activity.getPackageName();
        try {
            activity.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, pkg));
        } catch (RuntimeException unavailable) {
            try {
                activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + pkg)));
            } catch (RuntimeException missing) {
                Toast.makeText(activity, "请在系统设置中管理分身空间通知", Toast.LENGTH_LONG).show();
            }
        }
    }

    static boolean result(Activity activity, int requestCode, int[] grants) {
        if (requestCode != REQUEST) return false;
        if (activity.isFinishing() || activity.isDestroyed() || grants.length == 0) return true;
        if (grants[0] != PackageManager.PERMISSION_GRANTED || !enabled(activity)) {
            new AlertDialog.Builder(activity).setTitle("分身空间通知未开启")
                    .setMessage("仍可正常创建分身。需要创建成功提醒时，可在系统设置中开启通知。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("去设置", (dialog, which) -> settings(activity)).show();
        }
        return true;
    }

    static void test(Activity activity) {
        if (!enabled(activity)) {
            Toast.makeText(activity, "请先开启分身空间通知", Toast.LENGTH_SHORT).show();
        } else if (send(activity, TEST, "测试通知", "分身空间通知已开启，点击返回首页。")) {
            Toast.makeText(activity, "测试通知已发送，请查看通知栏", Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(activity, "测试通知发送失败，请检查系统通知设置", Toast.LENGTH_SHORT).show();
        }
    }

    static void created(Context context) {
        if (enabled(context)) send(context, CREATED, "分身创建成功", "点击返回首页查看。");
    }

    private static boolean send(Context context, int id, String title, String text) {
        try {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager == null) return false;
            manager.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "分身空间提醒", NotificationManager.IMPORTANCE_DEFAULT));
            Intent home = new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pending = PendingIntent.getActivity(context, 0, home, PendingIntent.FLAG_IMMUTABLE);
            Notification notice = new Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_host_notice).setColor(Ui.BLUE)
                    .setContentTitle(title).setContentText(text).setContentIntent(pending)
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).build();
            manager.notify(CHANNEL, id, notice);
            return true;
        } catch (RuntimeException unavailable) {
            // A revoked permission or unavailable system service must not affect clone creation.
            return false;
        }
    }
}
