package com.clonebox.app;

import android.app.Application;
import android.content.Context;

/** The launcher, settings, map and updater must work independently of the container. */
public final class CloneApplication extends Application {
    static volatile String engineError;
    static volatile boolean engineReady;
    private boolean host;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        String name=Application.getProcessName();
        host=name==null || name.equals(base.getApplicationInfo().processName) || name.equals(base.getPackageName());
        if (host) return;
        // Android creates the server's content provider before Application.onCreate().
        try { EngineBootstrap.attachChild(base); }
        catch(Throwable error) { engineError=android.util.Log.getStackTraceString(error); }
    }
    @Override public void onCreate() {
        super.onCreate();
        if (host) {
            try { StartupDiagnostics.begin(this); }
            catch (RuntimeException ignored) { /* Diagnostics must never prevent startup. */ }
            return;
        }
        if(engineError==null) {
            try { EngineBootstrap.initializeChild(); }
            catch(Throwable error) { engineError=android.util.Log.getStackTraceString(error); }
        }
    }
}
