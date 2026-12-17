"""Apply after the ordinary Bcore staging rules. Never edit the pinned source tree."""


def _one(text, before, after):
    if text.count(before) != 1:
        raise ValueError("Unexpected notification adaptation site: " + before)
    return text.replace(before, after)


def adapt(name, text):
    if name == "BActivityThread":
        # Reuse the guest manifest declarations collected during bind. The caller
        # still consults Android whenever this extra restriction allows a check.
        marker = "java.util.List<String> declared = networkDeclarations;"
        return _one(text, marker, marker + """
        if (android.Manifest.permission.POST_NOTIFICATIONS.equals(permission)) {
            AppBindData bound = currentActivityThread().mBoundApplication;
            return bound == null || top.niunaijun.blackbox.GuestNotifications.denied(
                    bound.appInfo.packageName, getUserId(), bound.appInfo.targetSdkVersion, declared);
        }""")
    if name == "IActivityManagerProxy":
        # The system ignores extras when comparing PendingIntents. A process slot
        # can be reused by another card before the first card's alert is tapped.
        marker = "ProxyPendingRecord.saveStub(shadow, intent, BActivityThread.getUserId());"
        return _one(text, marker, """shadow.setIdentifier("clonebox:" + BActivityThread.getUserId()
                                + ":" + BActivityThread.getAppPackageName() + ":" + intent.filterHashCode());
                        """ + marker)
    if name == "INotificationManagerProxy":
        text = _one(text, "import android.app.Notification;", """import android.app.Notification;
import android.app.NotificationManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.GuestNotifications;""")
        return _one(text, "        MethodParameterUtils.replaceAllAppPkg(args);", """
        if (!BlackBoxCore.get().isBlackProcess()) return super.invoke(proxy, method, args);
        String pkg = BActivityThread.getAppPackageName();
        switch (method.getName()) {
            case "areNotificationsEnabled":
            case "areNotificationsEnabledForPackage":
            case "getPackageImportance":
                boolean importance = method.getName().equals("getPackageImportance");
                if (pkg == null || args == null || args.length == 0
                        || !(pkg.equals(args[0]) || BlackBoxCore.getHostPkg().equals(args[0]))
                        || BActivityThread.missingNetworkPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        || BlackBoxCore.getContext().checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    if (importance) return NotificationManager.IMPORTANCE_NONE;
                    return false;
                }
                args[0] = BlackBoxCore.getHostPkg();
                if (method.getName().equals("areNotificationsEnabledForPackage") && args.length > 1) {
                    if (!(args[1] instanceof Integer uid)
                            || (uid != BActivityThread.getBAppId() && uid != BlackBoxCore.getHostUid())) return false;
                    args[1] = BlackBoxCore.getHostUid();
                }
                break;
            case "getAppActiveNotifications":
                args[0] = BlackBoxCore.getHostPkg();
                return GuestNotifications.active(super.invoke(proxy, method, args));
            case "cancelAllNotifications":
                if (pkg != null) GuestNotifications.cancelCurrent();
                return null;
            case "getNotificationChannelGroup":
                List<NotificationChannelGroup> groups = BNotificationManager.get().getNotificationChannelGroups(pkg);
                if (groups != null) for (NotificationChannelGroup group : groups)
                    if (group.getId().equals(args[args.length - 1])) return group;
                return null;
            case "enqueueNotificationWithTag":
            case "cancelNotificationWithTag":
            case "getNotificationChannel":
            case "getNotificationChannels":
            case "getNotificationChannelGroups":
            case "createNotificationChannels":
            case "createNotificationChannelGroups":
            case "deleteNotificationChannel":
            case "deleteNotificationChannelGroup":
                // These already have guest-only handlers. A tag or channel ID
                // equal to a package name is data, not the caller's package.
                break;
            default:
                MethodParameterUtils.replaceAllAppPkg(args);
        }""")
    if name == "BNotificationManagerService":
        # The original stores IDs in memory, hashes (pkg + user + id) without the
        # tag, and deletes all channels on process death. Use the actual Android
        # channel state and scoped notification tags instead, even after restart.
        if "public static int getNotificationId(" not in text:
            raise ValueError("Unexpected BNotificationManagerService")
        return _SERVICE
    return text


_SERVICE = """package top.niunaijun.blackbox.core.system.notification;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import java.util.List;
import top.niunaijun.blackbox.core.system.ISystemService;
import static top.niunaijun.blackbox.GuestNotifications.caller;

public final class BNotificationManagerService extends IBNotificationManagerService.Stub implements ISystemService {
    private static final BNotificationManagerService INSTANCE = new BNotificationManagerService();
    public static BNotificationManagerService get() { return INSTANCE; }
    @Override public void systemReady() { NotificationChannelManager.get(); }

    @Override public NotificationChannel getNotificationChannel(String id, int user) {
        return caller(user).channel(id);
    }
    @Override public List<NotificationChannel> getNotificationChannels(String ignored, int user) {
        return caller(user).channels();
    }
    @Override public List<NotificationChannelGroup> getNotificationChannelGroups(String ignored, int user) {
        return caller(user).groups();
    }
    @Override public void createNotificationChannel(NotificationChannel channel, int user) {
        caller(user).createChannel(channel);
    }
    @Override public void createNotificationChannelGroup(NotificationChannelGroup group, int user) {
        caller(user).createGroup(group);
    }
    @Override public void deleteNotificationChannel(String id, int user) {
        caller(user).deleteChannel(id);
    }
    @Override public void deleteNotificationChannelGroup(String id, int user) {
        caller(user).deleteGroup(id);
    }
    @Override public void enqueueNotificationWithTag(int id, String tag, Notification notification, int user) {
        caller(user).post(id, tag, notification);
    }
    @Override public void cancelNotificationWithTag(int id, String tag, int user) {
        caller(user).cancelOne(id, tag);
    }

    public void deletePackageNotification(String pkg, int user) {
        // Called on process death, not uninstall. Keep alerts and channel settings.
        // Explicit card removal is handled by the companion control process.
    }
}
"""
