package top.niunaijun.blackbox;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContentProviderClient;
import android.util.Log;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback;
import top.niunaijun.blackbox.app.configuration.ClientConfiguration;
import top.niunaijun.blackbox.proxy.ProxyManifest;

public final class LabApplication extends Application {
    static final String ID = BuildConfig.APPLICATION_ID;
    static final String TARGET = "com.kyepartner.express";
    static final String PROBE = "com.clonebox.probe.providers";
    static final String WEB_PROBE = "com.clonebox.webprobe";
    private static File stages;
    private ContentProviderClient engineConnection;

    static void mark(String message) {
        if (!BuildConfig.DEBUG) return;
        Log.i("CloneBoxBBR", message);
        try (FileWriter out = new FileWriter(stages, !message.startsWith("test="))) {
            out.write(android.os.Process.myPid() + " " + message + "\n");
        } catch (IOException e) {
            Log.e("CloneBoxBBR", "stage unavailable");
        }
    }

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        if (!ID.equals(base.getPackageName())) throw new IllegalStateException();
        GuestAccess.init(base);
        GuestLocation.init(base);
        stages = new File(base.getNoBackupFilesDir(), "lab-stages");
        BlackBoxCore core = BlackBoxCore.get();
        core.doAttachBaseContext(base, new ClientConfiguration() {
            @Override public String getHostPackageName() { return ID; }
            @Override public boolean isEnableDaemonService() { return false; }
            @Override public boolean isEnableLauncherActivity() { return false; }
        });
        core.addAppLifecycleCallback(new AppLifecycleCallback() {
            @Override public void beforeCreateApplication(String pkg, String process, Context context, int user) {
                if (user < 0 || pkg == null || ID.equals(pkg) || "com.clonebox.app".equals(pkg)
                        || (BuildConfig.DEBUG && !(TARGET.equals(pkg) || PROBE.equals(pkg) || WEB_PROBE.equals(pkg)))) {
                    throw new SecurityException("Unexpected guest");
                }
                mark("guest-attach");
                LocationDiagnostics.send("route", "attach");
                GuestAccess.useLiveChecks();
                checkLocation(context, pkg, user, "attach");
                try {
                    android.os.Environment.isExternalStorageRemovable();
                    mark("volume-ok");
                } catch (RuntimeException error) {
                    mark("volume-error " + error.getClass().getSimpleName());
                }
            }
            @Override public void beforeApplicationOnCreate(String pkg, String process, Application app, int user) {
                mark("application-create");
                checkLocation(app, pkg, user, "application");
            }
            @Override public void afterApplicationOnCreate(String pkg, String process, Application app, int user) {
                mark("application-created");
                LocationDiagnostics.send("route", "application");
                if (BuildConfig.DEBUG && (PROBE.equals(pkg) || WEB_PROBE.equals(pkg))) {
                    boolean internet = app.checkSelfPermission(android.Manifest.permission.INTERNET)
                            == android.content.pm.PackageManager.PERMISSION_GRANTED;
                    mark("internet-matches-manifest=" + (internet == WEB_PROBE.equals(pkg)));
                }
                app.registerActivityLifecycleCallbacks(new AppLifecycleCallback() {
                    private final java.util.Set<Activity> active = java.util.Collections.newSetFromMap(
                            new java.util.IdentityHashMap<>());
                    private void start(Activity activity) {
                        if (pkg.equals(activity.getPackageName()) && active.add(activity))
                            GuestLocation.visible(pkg, user, true);
                    }
                    @Override public void onActivityPreCreated(Activity activity, android.os.Bundle state) {
                        start(activity);
                        if (pkg.equals(activity.getPackageName())) checkLocation(activity, pkg, user, "activity");
                    }
                    @Override public void onActivityPreStarted(Activity activity) {
                        LocationDiagnostics.send("route", "started-ui");
                        start(activity);
                    }
                    @Override public void onActivityStopped(Activity activity) {
                        if (active.remove(activity)) GuestLocation.visible(pkg, user, false);
                    }
                    @Override public void onActivityDestroyed(Activity activity) {
                        if (active.remove(activity)) GuestLocation.visible(pkg, user, false);
                    }
                    @Override public void onActivityResumed(Activity activity) {
                        LocationDiagnostics.send("route", "resumed-ui");
                        if (pkg.equals(activity.getPackageName())) {
                            checkLocation(activity, pkg, user, "resumed");
                            LocationDiagnostics.send("route", "resumed");
                            mark("resumed " + activity.getClass().getSimpleName());
                        }
                    }
                });
            }
        });
    }

    private static void checkLocation(Context guest, String pkg, int user, String stage) {
        boolean ok = GuestLocation.install(guest, pkg, user) && GuestLocation.verify(guest, pkg, user);
        mark("local-" + stage + "=" + ok);
        if (!ok && !BuildConfig.DEBUG) throw new IllegalStateException("Location unavailable in clone");
    }

    @Override public void onCreate() {
        super.onCreate();
        // The guest calls the engine throughout its lifetime, including inside
        // onResume. Make that dependency visible to Android's process freezer.
        // An unstable provider reference does not keep a dead server alive.
        if (BlackBoxCore.get().isBlackProcess()) {
            engineConnection = getContentResolver().acquireUnstableContentProviderClient(
                    ProxyManifest.getBindProvider());
        }
        BlackBoxCore.get().doCreate();
        mark("engine-ready");
    }

    @Override public void onTerminate() {
        if (engineConnection != null) engineConnection.close();
        super.onTerminate();
    }
}
