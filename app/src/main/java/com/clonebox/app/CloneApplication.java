package com.clonebox.app;

import android.app.Application;
import android.content.Context;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.stub.VASettings;

public final class CloneApplication extends Application {
    public static volatile String engineError;
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        try {
            // Xposed is not needed for app cloning or virtual location.
            base.getFileStreamPath(".disable_xposed").createNewFile();
            VASettings.ENABLE_IO_REDIRECT = true;
            VASettings.ENABLE_SELECTED_PHOTOS = true;
            VASettings.ENABLE_INNER_SHORTCUT = false;
            VirtualCore.get().startup(base);
        } catch (Throwable error) { engineError = android.util.Log.getStackTraceString(error); }
    }
    @Override public void onCreate() {
        super.onCreate();
        if (engineError == null) {
            try { VirtualCore.get().initialize(new VirtualCore.VirtualInitializer() {}); }
            catch (Throwable error) { engineError = android.util.Log.getStackTraceString(error); }
        }
    }
}
