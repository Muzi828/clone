// IUiCallback.aidl
package com.lody.virtual.server.interfaces;

interface IUiCallback {
    void onAppStarting(in String packageName, in int userId);
    void onAppOpened(in String packageName, in int userId);
    void onOpenFailed(in String packageName, in int userId);
}
