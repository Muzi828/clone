package com.lody.virtual.client.hook.providers;

import com.lody.virtual.client.ipc.VirtualLocationManager;
import com.lody.virtual.client.stub.VASettings;

/** Synthetic capabilities exposed by this container, never grants on Android's real providers. */
public final class VirtualPermissionPolicy {
    private VirtualPermissionPolicy() { }

    public static boolean grants(String permission, String packageName, int userId) {
        if (!VASettings.ENABLE_SELECTED_PHOTOS || packageName == null || userId < 0) return false;
        if ("android.permission.READ_EXTERNAL_STORAGE".equals(permission) ||
                "android.permission.READ_MEDIA_IMAGES".equals(permission) ||
                "android.permission.READ_MEDIA_VISUAL_USER_SELECTED".equals(permission)) return true;
        if ("android.permission.ACCESS_FINE_LOCATION".equals(permission) ||
                "android.permission.ACCESS_COARSE_LOCATION".equals(permission) ||
                "android.permission.ACCESS_BACKGROUND_LOCATION".equals(permission)) {
            try {
                return VirtualLocationManager.get().getMode(userId, packageName) == VirtualLocationManager.MODE_USE_SELF &&
                        VirtualLocationManager.get().getLocation(userId, packageName) != null;
            } catch (Throwable unavailable) { return false; }
        }
        return false;
    }
}
