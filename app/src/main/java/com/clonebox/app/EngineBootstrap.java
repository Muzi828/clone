package com.clonebox.app;

import android.content.Context;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.stub.VASettings;

/** Kept separate so Android can load the launcher without resolving any engine types. */
final class EngineBootstrap {
    private static void configure(Context context) throws java.io.IOException {
        context.getFileStreamPath(".disable_xposed").createNewFile();
        VASettings.ENABLE_IO_REDIRECT=true;
        VASettings.ENABLE_SELECTED_PHOTOS=true;
        VASettings.ENABLE_INNER_SHORTCUT=false;
        VASettings.RESERVE_USER_ZERO_FOR_TEMPLATES=true;
    }
    static void attachChild(Context base) throws Throwable {
        configure(base);
        VirtualCore.get().startup(base);
    }
    static void initializeChild() {
        VirtualCore.get().initialize(new VirtualCore.VirtualInitializer(){});
    }
    static synchronized void prepareHost(Context app) {
        if (CloneApplication.engineReady) return;
        try {
            configure(app);
            VirtualCore.get().prepareHost(app);
            CloneApplication.engineReady=true;
            CloneApplication.engineError=null;
        } catch (Throwable e) {
            CloneApplication.engineError=android.util.Log.getStackTraceString(e);
            throw new IllegalStateException("分身服务准备失败，请在「我的」查看设备诊断。",e);
        }
    }
}
