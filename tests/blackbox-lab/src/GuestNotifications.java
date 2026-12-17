package top.niunaijun.blackbox;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Process;
import android.service.notification.StatusBarNotification;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import black.android.app.BRNotificationChannel;
import black.android.app.BRNotificationChannelGroup;
import black.android.app.BRNotificationO;
import black.android.content.pm.BRParceledListSlice;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.core.system.BProcessManagerService;
import top.niunaijun.blackbox.core.system.ProcessRecord;
import top.niunaijun.blackbox.core.system.pm.BPackageManagerService;
import top.niunaijun.blackbox.fake.frameworks.BNotificationManager;
import top.niunaijun.blackbox.utils.compat.ParceledListSliceCompat;

/** All system notifications belong to the companion. Never use the installed app as sender. */
public final class GuestNotifications {
    private final Context host;
    private final NotificationManager manager;
    private final String pkg, prefix;
    private final int user;

    private GuestNotifications(Context ctx, String pkg, int user) {
        if (pkg == null || pkg.isEmpty() || user < 0 || pkg.equals(LabApplication.ID))
            throw new IllegalArgumentException("Invalid guest");
        this.host = ctx;
        this.pkg = pkg;
        this.user = user;
        manager = ctx.getSystemService(NotificationManager.class);
        prefix = "clonebox:" + user + ":" + pkg + ":";
    }

    /** Resolve the owner in the service, never from the caller's package argument. */
    public static GuestNotifications caller(int requestedUser) {
        ProcessRecord process = BProcessManagerService.get().findProcessByPid(Binder.getCallingPid());
        if (Binder.getCallingUid() != Process.myUid() || process == null || process.userId != requestedUser)
            throw new SecurityException("Unknown notification owner");
        return new GuestNotifications(BlackBoxCore.getContext(), process.getPackageName(), process.userId);
    }

    private static GuestNotifications current() {
        return new GuestNotifications(BlackBoxCore.getContext(), BActivityThread.getAppPackageName(),
                BActivityThread.getUserId());
    }

    public static boolean denied(String pkg, int user, int targetSdk, List<String> declarations) {
        return pkg == null || !GuestAccess.notifications(pkg, user)
                || (targetSdk >= 33 && (declarations == null
                    || !declarations.contains(Manifest.permission.POST_NOTIFICATIONS)));
    }

    private boolean allowed() {
        if (!GuestAccess.notifications(pkg, user)
                || host.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED || !manager.areNotificationsEnabled()) return false;
        PackageInfo info = BPackageManagerService.get().getPackageInfo(pkg, PackageManager.GET_PERMISSIONS, user);
        return info != null && info.applicationInfo != null && !denied(pkg, user,
                info.applicationInfo.targetSdkVersion, info.requestedPermissions == null
                        ? null : Arrays.asList(info.requestedPermissions));
    }

    // Prefixing every ID (including ones that already look scoped) prevents collisions.
    private String scope(String id) { return id == null ? null : prefix + id; }
    private String local(String id) {
        return id != null && id.startsWith(prefix) ? id.substring(prefix.length()) : null;
    }
    private String tag(String tag) { return scope(tag == null ? "0" : "1" + tag); }

    public void createChannel(NotificationChannel channel) {
        if (channel == null || channel.getId() == null) return;
        String id = scope(channel.getId());
        BRNotificationChannel.get(channel)._set_mId(id);
        if (!id.equals(channel.getId())) return;
        channel.setGroup(scope(channel.getGroup()));
        manager.createNotificationChannel(channel);
    }

    public void createGroup(NotificationChannelGroup group) {
        if (group == null || group.getId() == null) return;
        String id = scope(group.getId());
        BRNotificationChannelGroup.get(group)._set_mId(id);
        if (id.equals(group.getId())) manager.createNotificationChannelGroup(group);
    }

    public void deleteChannel(String id) {
        if (id != null) manager.deleteNotificationChannel(scope(id));
    }
    public void deleteGroup(String id) {
        if (id != null) manager.deleteNotificationChannelGroup(scope(id));
    }

    private NotificationChannel restore(NotificationChannel channel) {
        if (channel == null) return null;
        String id = local(channel.getId());
        if (id == null) return null;
        BRNotificationChannel.get(channel)._set_mId(id);
        channel.setGroup(local(channel.getGroup()));
        return id.equals(channel.getId()) ? channel : null;
    }
    public NotificationChannel channel(String id) {
        return id == null ? null : restore(manager.getNotificationChannel(scope(id)));
    }
    public List<NotificationChannel> channels() {
        List<NotificationChannel> result = new ArrayList<>();
        for (NotificationChannel channel : manager.getNotificationChannels())
            if (restore(channel) != null) result.add(channel);
        return result;
    }
    public List<NotificationChannelGroup> groups() {
        List<NotificationChannelGroup> result = new ArrayList<>();
        for (NotificationChannelGroup group : manager.getNotificationChannelGroups()) {
            String id = local(group.getId());
            if (id == null) continue;
            BRNotificationChannelGroup.get(group)._set_mId(id);
            List<NotificationChannel> own = new ArrayList<>();
            for (NotificationChannel channel : group.getChannels())
                if (restore(channel) != null) own.add(channel);
            BRNotificationChannelGroup.get(group)._set_mChannels(own);
            if (id.equals(group.getId())) result.add(group);
        }
        return result;
    }

    public void post(int id, String originalTag, Notification notification) {
        if (notification == null || notification.getChannelId() == null || !allowed()) return;
        String channelId = scope(notification.getChannelId());
        NotificationChannel channel = manager.getNotificationChannel(channelId);
        if (channel == null || channel.getImportance() == NotificationManager.IMPORTANCE_NONE) return;
        String group = scope(notification.getGroup());
        BRNotificationO.get(notification)._set_mChannelId(channelId);
        if (group != null) BRNotificationO.get(notification)._set_mGroupKey(group);
        if (!channelId.equals(notification.getChannelId())
                || !java.util.Objects.equals(group, notification.getGroup())) return;
        String key = tag(originalTag);
        manager.notify(key, id, notification);
        // A settings change can race the remote notify() transaction.
        if (!GuestAccess.notifications(pkg, user)) manager.cancel(key, id);
    }

    public void cancelOne(int id, String originalTag) {
        manager.cancel(tag(originalTag), id);
    }

    /** A local settings check. No message content or account information. */
    static boolean test(Context ctx, String pkg, int user) {
        if (!LabApplication.ID.equals(ctx.getPackageName()) || !GuestAccess.notifications(pkg, user))
            return false;
        try {
            GuestNotifications owner = new GuestNotifications(ctx, pkg, user);
            if (!owner.manager.areNotificationsEnabled() || ctx.checkSelfPermission(
                    Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false;
            String channel = owner.scope("settings_test");
            owner.manager.createNotificationChannel(new NotificationChannel(
                    channel, "分身通知测试", NotificationManager.IMPORTANCE_DEFAULT));
            NotificationChannel active = owner.manager.getNotificationChannel(channel);
            if (active == null || active.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
            Notification notice = new Notification.Builder(ctx, channel)
                    .setSmallIcon(android.R.drawable.ic_dialog_info).setColor(0xff4263eb)
                    .setContentTitle("分身空间 · 通知测试").setContentText("此分身可以在通知栏显示提醒。")
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).build();
            owner.manager.notify(owner.scope("test"), 1, notice);
            return true;
        } catch (RuntimeException denied) { return false; }
    }

    /** Called by the companion control process after disabling or deleting one card. */
    public static void cancel(Context ctx, String pkg, int user) {
        if (!LabApplication.ID.equals(ctx.getPackageName())) throw new SecurityException();
        GuestNotifications owner = new GuestNotifications(ctx, pkg, user);
        for (StatusBarNotification entry : owner.manager.getActiveNotifications()) {
            if (LabApplication.ID.equals(entry.getPackageName()) && owner.local(entry.getTag()) != null)
                owner.manager.cancel(entry.getTag(), entry.getId());
        }
    }

    /** Filter the system reply before any guest sees other cards' notification data. */
    @SuppressWarnings("deprecation")
    public static Object active(Object raw) {
        GuestNotifications owner = current();
        List<StatusBarNotification> visible = new ArrayList<>();
        List<?> entries = raw instanceof List<?> list ? list :
                raw instanceof StatusBarNotification[] array ? Arrays.asList(array) :
                raw == null ? null : BRParceledListSlice.get(raw).getList();
        if (entries != null) for (Object item : entries) {
            if (!(item instanceof StatusBarNotification entry)
                    || !LabApplication.ID.equals(entry.getPackageName())) continue;
            String key = owner.local(entry.getTag());
            if (key == null || !(key.equals("0") || key.startsWith("1"))) continue;
            Notification n = entry.getNotification().clone();
            BRNotificationO.get(n)._set_mChannelId(owner.local(n.getChannelId()));
            BRNotificationO.get(n)._set_mGroupKey(owner.local(n.getGroup()));
            visible.add(new StatusBarNotification(owner.pkg, owner.pkg, entry.getId(),
                    key.equals("0") ? null : key.substring(1), Process.myUid(), 0, 0,
                    n, entry.getUser(), entry.getPostTime()));
        }
        if (raw instanceof List<?>) return visible;
        if (raw instanceof StatusBarNotification[]) return visible.toArray(new StatusBarNotification[0]);
        return ParceledListSliceCompat.create(visible);
    }

    /** getActiveNotifications() is already filtered and uses the guest's original tags. */
    public static void cancelCurrent() {
        for (StatusBarNotification entry : current().manager.getActiveNotifications())
            BNotificationManager.get().cancelNotificationWithTag(entry.getId(), entry.getTag());
    }
}
