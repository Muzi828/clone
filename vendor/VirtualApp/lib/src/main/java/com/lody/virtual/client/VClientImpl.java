// CloneBox modification notice: this file differs from the pinned upstream; see THIRD_PARTY.md and repository history.
package com.lody.virtual.client;

import android.annotation.SuppressLint;
import android.app.Application;
import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentProviderClient;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.os.Binder;
import android.os.Build;
import android.os.ConditionVariable;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.os.Message;
import android.os.RemoteException;
import android.text.TextUtils;
import android.os.StrictMode;
import android.system.ErrnoException;
import android.system.Os;

import com.lody.virtual.client.core.CrashHandler;
import com.lody.virtual.client.core.InvocationStubManager;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.env.SpecialComponentList;
import com.lody.virtual.client.env.VirtualRuntime;
import com.lody.virtual.client.fixer.ContextFixer;
import com.lody.virtual.client.hook.delegate.AppInstrumentation;
import com.lody.virtual.client.hook.providers.ProviderHook;
import com.lody.virtual.client.hook.proxies.am.HCallbackStub;
import com.lody.virtual.client.hook.secondary.ProxyServiceFactory;
import com.lody.virtual.client.ipc.VActivityManager;
import com.lody.virtual.client.ipc.VDeviceManager;
import com.lody.virtual.client.ipc.VPackageManager;
import com.lody.virtual.client.ipc.VirtualStorageManager;
import com.lody.virtual.client.stub.VASettings;
import com.lody.virtual.helper.compat.BuildCompat;
import com.lody.virtual.helper.compat.StorageManagerCompat;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.os.VEnvironment;
import com.lody.virtual.os.VUserHandle;
import com.lody.virtual.remote.InstalledAppInfo;
import com.lody.virtual.remote.PendingResultData;
import com.lody.virtual.remote.VDeviceInfo;
import com.lody.virtual.server.interfaces.IUiCallback;

import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import mirror.android.app.ActivityThread;
import mirror.android.app.ActivityThreadNMR1;
import mirror.android.app.ContextImpl;
import mirror.android.app.IActivityManager;
import mirror.android.app.LoadedApk;
import mirror.android.content.ContentProviderHolderOreo;
import mirror.android.providers.Settings;
import mirror.android.renderscript.RenderScriptCacheDir;
import mirror.android.security.net.config.ApplicationConfig;
import mirror.android.view.HardwareRenderer;
import mirror.android.view.RenderScript;
import mirror.android.view.ThreadedRenderer;
import mirror.com.android.internal.content.ReferrerIntent;
import mirror.dalvik.system.VMRuntime;
import mirror.java.lang.ThreadGroupN;

import static com.lody.virtual.os.VUserHandle.getUserId;

/**
 * @author Lody
 */

public final class VClientImpl extends IVClient.Stub {

    private static final int NEW_INTENT = 11;
    private static final int RECEIVER = 12;

    private static final String TAG = VClientImpl.class.getSimpleName();
    @SuppressLint("StaticFieldLeak")
    private static final VClientImpl gClient = new VClientImpl();
    private final H mH = new H();
    private volatile ConditionVariable mTempLock;
    private Instrumentation mInstrumentation = AppInstrumentation.getDefault();
    private volatile IBinder token;
    private volatile int vuid;
    private VDeviceInfo deviceInfo;
    private AppBindData mBoundApplication;
    private Application mInitialApplication;
    private CrashHandler crashHandler;
    private IUiCallback mUiCallback;
    private final PrivateBindings bindings = new PrivateBindings();

    private void checkServiceManager() {
        VirtualCore core = VirtualCore.get();
        if (android.os.Binder.getCallingUid() != core.myUid()
                || android.os.Binder.getCallingPid() != core.getSystemPid() || token == null) {
            throw new SecurityException("Only the container service manager can schedule bindings");
        }
    }
    @Override public void scheduleBinding(int command, IBinder serviceToken,
                                           android.content.pm.ServiceInfo info, Intent request, int startId) {
        checkServiceManager();
        bindings.schedule(this, command, serviceToken, info, request, startId);
    }
    @Override public void bindingResult(IBinder connection, ComponentName component,
                                        IBinder endpoint, boolean dead) {
        checkServiceManager();
        if (!(connection instanceof com.lody.virtual.client.hook.secondary.ServiceConnectionDelegate)
                || component == null || !component.getPackageName().equals(getCurrentPackage())) {
            throw new SecurityException("Binding is not local to this application");
        }
        com.lody.virtual.client.hook.secondary.ServiceConnectionDelegate callback =
                (com.lody.virtual.client.hook.secondary.ServiceConnectionDelegate) connection;
        VirtualRuntime.getUIHandler().post(() -> callback.localResult(component,endpoint,dead));
    }

    public static VClientImpl get() {
        return gClient;
    }

    public boolean isBound() {
        return mBoundApplication != null;
    }

    public VDeviceInfo getDeviceInfo() {
        if (deviceInfo == null) {
            synchronized (this) {
                if (deviceInfo == null) {
                    deviceInfo = VDeviceManager.get().getDeviceInfo(getUserId(vuid));
                }
            }
        }
        return deviceInfo;
    }

    public Application getCurrentApplication() {
        return mInitialApplication;
    }

    public String getCurrentPackage() {
        return mBoundApplication != null ?
                mBoundApplication.appInfo.packageName : VPackageManager.get().getNameForUid(getVUid());
    }

    public ApplicationInfo getCurrentApplicationInfo() {
        return mBoundApplication != null ? mBoundApplication.appInfo : null;
    }

    public CrashHandler getCrashHandler() {
        return crashHandler;
    }

    public void setCrashHandler(CrashHandler crashHandler) {
        this.crashHandler = crashHandler;
    }

    public int getVUid() {
        return vuid;
    }

    public int getBaseVUid() {
        return VUserHandle.getAppId(vuid);
    }

    /**
     * Returns the LoadedApk from the bound application's context.
     * Used by TransactionHandlerProxy to set the correct LoadedApk on ActivityClientRecords
     * instead of null, ensuring the activity uses the same Resources/AssetManager
     * that was set up during bindApplication.
     */
    public Object getLoadedApk() {
        return mBoundApplication != null ? mBoundApplication.info : null;
    }

    public ClassLoader getClassLoader(ApplicationInfo appInfo) {
        Context context = createPackageContext(appInfo.packageName);
        return context.getClassLoader();
    }

    public ClassLoader getClassLoader(String packageName) {
        Context context = createPackageContext(packageName);
        return context.getClassLoader();
    }

    private void sendMessage(int what, Object obj) {
        Message msg = Message.obtain();
        msg.what = what;
        msg.obj = obj;
        mH.sendMessage(msg);
    }

    @Override
    public IBinder getAppThread() {
        return ActivityThread.getApplicationThread.call(VirtualCore.mainThread());
    }

    @Override
    public IBinder getToken() {
        return token;
    }

    public synchronized boolean initProcess(IBinder token, int vuid) {
        // A surviving child retains class loaders and location listeners. A new
        // service instance must allocate its own process, never reuse this one.
        if (token == null) return false;
        if (this.token != null) return this.token.equals(token) && this.vuid == vuid;
        this.vuid = vuid;
        this.token = token;
        return true;
    }

    private void handleNewIntent(NewIntentData data) {
        Intent intent;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            intent = ReferrerIntent.ctor.newInstance(data.intent, data.creator);
        } else {
            intent = data.intent;
        }
        if (ActivityThread.performNewIntents != null) {
            ActivityThread.performNewIntents.call(
                    VirtualCore.mainThread(),
                    data.token,
                    Collections.singletonList(intent)
            );
        } else {
            if (BuildCompat.isQ()) {
                // On Android 12+ (S), handleNewIntent takes ActivityClientRecord instead of IBinder.
                // Look up the ActivityClientRecord from the token.
                if (Build.VERSION.SDK_INT >= 31) { // Android 12 (S)
                    try {
                        Object mainThread = VirtualCore.mainThread();
                        // Get the mActivities map from ActivityThread
                        Map<IBinder, ?> activities = (Map<IBinder, ?>) mirror.android.app.ActivityThread.TYPE
                                .getDeclaredField("mActivities").get(mainThread);
                        if (activities != null) {
                            Object activityClientRecord = activities.get(data.token);
                            if (activityClientRecord != null) {
                                ActivityThread.handleNewIntent.call(mainThread, activityClientRecord, Collections.singletonList(intent));
                                return;
                            }
                        }
                    } catch (Throwable e) {
                        VLog.w(TAG, "Failed to get ActivityClientRecord for handleNewIntent", e);
                    }
                }
                // Fallback for older Android versions
                ActivityThread.handleNewIntent.call(VirtualCore.mainThread(), data.token, Collections.singletonList(intent));
            } else {
                ActivityThreadNMR1.performNewIntents.call(
                        VirtualCore.mainThread(),
                        data.token,
                        Collections.singletonList(intent),
                        true);
            }
        }
    }

    public void bindApplicationForActivity(final String packageName, final String processName, final Intent intent) {
        mUiCallback = VirtualCore.getUiCallback(intent);
        if (mUiCallback != null) {
            try {
                mUiCallback.onAppStarting(packageName, VUserHandle.myUserId());
            } catch (RemoteException ignored) { /* The parent may have been recreated. */ }
        }
        bindApplication(packageName, processName);
    }

    public void bindApplication(final String packageName, final String processName) {
        final ConditionVariable lock = new ConditionVariable();
        if (Looper.getMainLooper() == Looper.myLooper()) {
            bindAndNotify(packageName, processName, lock);
        } else {
            if (!VirtualRuntime.getUIHandler().post(new Runnable() {
                @Override
                public void run() {
                    bindAndNotify(packageName, processName, lock);
                }
            })) throw new IllegalStateException("Application thread unavailable");
            lock.block();
        }
    }

    private void bindAndNotify(String packageName, String processName, ConditionVariable lock) {
        try {
            bindApplicationNoCheck(packageName, processName, lock);
        } catch (RuntimeException | Error failure) {
            if (mUiCallback != null) {
                try {
                    mUiCallback.onOpenFailed(packageName, VUserHandle.myUserId());
                } catch (RemoteException ignored) { }
            }
            throw failure;
        } finally {
            if (mTempLock == lock) mTempLock = null;
            lock.open();
        }
    }

    private void bindApplicationNoCheck(String packageName, String processName, ConditionVariable lock) {
        VDeviceInfo deviceInfo = getDeviceInfo();
        if (processName == null) {
            processName = packageName;
        }
        mTempLock = lock;
        try {
            // Leave Android's normal crash reporting and thread groups intact when
            // the host has not registered a handler.
            if (crashHandler != null) setupUncaughtHandler();
        } catch (Throwable e) {
            e.printStackTrace();
        }
        try {
            fixInstalledProviders();
        } catch (Throwable e) {
            e.printStackTrace();
        }
        mirror.android.os.Build.SERIAL.set(deviceInfo.serial);
        mirror.android.os.Build.DEVICE.set(Build.DEVICE.replace(" ", "_"));
        ActivityThread.mInitialApplication.set(
                VirtualCore.mainThread(),
                null
        );
        AppBindData data = new AppBindData();
        InstalledAppInfo info = VirtualCore.get().getInstalledAppInfo(packageName, 0);
        if (info == null) {
            throw new IllegalStateException("Missing installed application");
        }
        data.appInfo = VPackageManager.get().getApplicationInfo(packageName,
                PackageManager.GET_META_DATA | PackageManager.GET_SHARED_LIBRARY_FILES, getUserId(vuid));
        if (data.appInfo == null) throw new IllegalStateException("Missing application metadata");
        data.processName = processName;
        data.appInfo.processName = processName;
        data.providers = VPackageManager.get().queryContentProviders(processName, getVUid(), PackageManager.GET_META_DATA);
        VLog.i(TAG, String.format("Binding application %s, (%s)", data.appInfo.packageName, data.processName));
        mBoundApplication = data;
        if (VASettings.ENABLE_SELECTED_PHOTOS && Build.VERSION.SDK_INT >= 31) {
            // ContextImpl uses this process-local cache before consulting the AMS hook.
            try {
                Class.forName("android.permission.PermissionManager")
                        .getDeclaredMethod("disablePermissionCache").invoke(null);
            } catch (Throwable error) {
                VLog.w(TAG, "Unable to disable permission cache; synthetic permissions may be unavailable", error);
            }
        }
        VirtualRuntime.setupRuntime(data.processName, data.appInfo);
        int targetSdkVersion = data.appInfo.targetSdkVersion;
        if (targetSdkVersion < Build.VERSION_CODES.GINGERBREAD) {
            StrictMode.ThreadPolicy newPolicy = new StrictMode.ThreadPolicy.Builder(StrictMode.getThreadPolicy()).permitNetwork().build();
            StrictMode.setThreadPolicy(newPolicy);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && targetSdkVersion < Build.VERSION_CODES.LOLLIPOP) {
            mirror.android.os.Message.updateCheckRecycle.call(targetSdkVersion);
        }
        if (VASettings.ENABLE_IO_REDIRECT) {
            startIOUniformer();
        }
        // Verified installed APKs use the platform's compiled code and library paths.
        // They have no private odex to redirect. Keep ART's loader untouched in this case.
        boolean privateCode = data.appInfo.sourceDir == null || !data.appInfo.sourceDir.startsWith("/data/app/");
        if (privateCode) NativeEngine.startDexOverride();
        NativeEngine.launchEngine(privateCode);
        Object mainThread = VirtualCore.mainThread();
        // The OS creates these for installed packages. Virtual users lack permission to
        // chown directories to the synthetic package's cache GID during Context setup.
        for (String folder : new String[]{"cache", "code_cache"}) {
            File dir = new File(data.appInfo.dataDir, folder);
            if (!dir.isDirectory() && !dir.mkdir() && !dir.isDirectory()) {
                throw new IllegalStateException("Unable to create private " + folder);
            }
        }
        Context context = createPackageContext(data.appInfo.packageName);
        try {
            System.setProperty("java.io.tmpdir", context.getCacheDir().getAbsolutePath());
        } catch (Throwable ignored) {
            VLog.e(TAG, "set tmp dir error:", ignored);
        }

        File codeCacheDir;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            codeCacheDir = context.getCodeCacheDir();
        } else {
            codeCacheDir = context.getCacheDir();
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            if (HardwareRenderer.setupDiskCache != null) {
                HardwareRenderer.setupDiskCache.call(codeCacheDir);
            }
        } else {
            if (ThreadedRenderer.setupDiskCache != null) {
                ThreadedRenderer.setupDiskCache.call(codeCacheDir);
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (RenderScriptCacheDir.setupDiskCache != null) {
                RenderScriptCacheDir.setupDiskCache.call(codeCacheDir);
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
            if (RenderScript.setupDiskCache != null) {
                RenderScript.setupDiskCache.call(codeCacheDir);
            }
        }
        Object boundApp = fixBoundApp(mBoundApplication);
        mBoundApplication.info = ContextImpl.mPackageInfo.get(context);
        mirror.android.app.ActivityThread.AppBindData.info.set(boundApp, data.info);
        VMRuntime.setTargetSdkVersion.call(VMRuntime.getRuntime.call(), data.appInfo.targetSdkVersion);

        boolean conflict = SpecialComponentList.ConflictInstrumentation.isConflictingInstrumentation(packageName);
        if (!conflict) {
            InvocationStubManager.getInstance().checkEnv(AppInstrumentation.class);
        }

        // Keep the platform's class loader hierarchy and null split names for
        // single APKs. Adding unrelated test jars after linking is unsupported.
        ClassLoader cl = LoadedApk.getClassLoader.call(data.info);
        Thread.currentThread().setContextClassLoader(cl);
        if (com.lody.virtual.BuildConfig.DEBUG) {
            ApplicationInfo loaded = LoadedApk.mApplicationInfo.get(data.info);
            android.util.Log.i("CloneBoxTest", "loader "
                    + "source=" + TextUtils.equals(loaded.sourceDir, data.appInfo.sourceDir)
                    + " native=" + TextUtils.equals(loaded.nativeLibraryDir, data.appInfo.nativeLibraryDir)
                    + " data=" + TextUtils.equals(loaded.dataDir, data.appInfo.dataDir)
                    + " single=" + (loaded.splitNames == null || loaded.splitNames.length == 0));
        }

        // Android P+ (API 28): Set the guest app's AppComponentFactory on the LoadedApk.
        // This is critical for apps using Hilt/Dagger DI, which require AppComponentFactory
        // to instantiate activities, services, etc. with injected dependencies.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && data.appInfo.appComponentFactory != null) {
            try {
                Class<?> factoryType = cl.loadClass(data.appInfo.appComponentFactory);
                if (!factoryType.isInstance(LoadedApk.mAppComponentFactory.get(data.info))) {
                    LoadedApk.mAppComponentFactory.set(data.info, factoryType.newInstance());
                }
            } catch (Throwable e) {
                VLog.w(TAG, "Failed to set AppComponentFactory: " + data.appInfo.appComponentFactory, e);
            }
        }

        if (Build.VERSION.SDK_INT >= 30)
            ApplicationConfig.setDefaultInstance.call(new Object[] { null });
        try {
            mInitialApplication = LoadedApk.makeApplication.callWithException(data.info, false, null);
            if (mInitialApplication == null) throw new IllegalStateException("Application was not created");
        } catch (Throwable failure) {
            VActivityManager.get().appDoneExecuting();
            throw new IllegalStateException("Unable to initialize " + packageName, failure);
        }

        mirror.android.app.ActivityThread.mInitialApplication.set(mainThread, mInitialApplication);

        // Ensure the Application's context has valid ApplicationInfo.
        // On Android 15 + virtual environments, context.getApplicationInfo() can return null
        // causing WebView/Chromium BuildInfo crash.
        try {
            ApplicationInfo appAI = mInitialApplication.getApplicationInfo();
            if (appAI == null) {
                VLog.w(TAG, "Application has null ApplicationInfo, fixing...");
                Context appBase = mInitialApplication.getBaseContext();
                if (appBase != null) {
                    Object pkgInfo = ContextImpl.mPackageInfo.get(appBase);
                    if (pkgInfo != null) {
                        LoadedApk.mApplicationInfo.set(pkgInfo, data.appInfo);
                    }
                }
            }
        } catch (Throwable e) {
            VLog.e(TAG, "Failed to check/fix ApplicationInfo", e);
        }

        ContextFixer.fixContext(mInitialApplication);

        if (Build.VERSION.SDK_INT >= 24 && "com.tencent.mm:recovery".equals(processName)) {
            fixWeChatRecovery(mInitialApplication);
        }
        if (data.providers != null) {
            installContentProviders(mInitialApplication, data.providers);
        }
        if (lock != null) {
            lock.open();
            mTempLock = null;
        }
        VirtualCore.get().getComponentDelegate().beforeApplicationCreate(mInitialApplication);
        try {
            mInstrumentation.callApplicationOnCreate(mInitialApplication);
            InvocationStubManager.getInstance().checkEnv(HCallbackStub.class);
            if (conflict) {
                InvocationStubManager.getInstance().checkEnv(AppInstrumentation.class);
            }
            Application createdApp = ActivityThread.mInitialApplication.get(mainThread);
            if (createdApp != null) {
                mInitialApplication = createdApp;
            }
        } catch (Exception e) {
            if (!mInstrumentation.onException(mInitialApplication, e)) {
                VActivityManager.get().appDoneExecuting();
                throw new RuntimeException(
                        "Unable to create application " + (mInitialApplication == null ? " [null application] " : mInitialApplication.getClass().getName())
                                + ": " + e.toString(), e);
            }
        }
        VActivityManager.get().appDoneExecuting();
        VirtualCore.get().getComponentDelegate().afterApplicationCreate(mInitialApplication);
    }

    private void fixWeChatRecovery(Application app) {
        try {
            Field field = app.getClassLoader().loadClass("com.tencent.recovery.Recovery").getField("context");
            field.setAccessible(true);
            if (field.get(null) != null) {
                return;
            }
            field.set(null, app.getBaseContext());
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private void setupUncaughtHandler() {
        // Also set a DefaultUncaughtExceptionHandler as a safety net.
        // On Android 12+, ThreadGroup internal fields may have changed,
        // causing the RootThreadGroup insertion to silently fail.
        // This ensures all uncaught exceptions (especially from WebView/Chromium
        // background threads) are caught and don't kill the virtual process.
        final Thread.UncaughtExceptionHandler previousHandler =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                CrashHandler handler = VClientImpl.gClient.crashHandler;
                if (handler != null) {
                    handler.handleUncaughtException(t, e);
                } else if (previousHandler != null) {
                    previousHandler.uncaughtException(t, e);
                } else {
                    VLog.e("uncaught", e);
                    System.exit(0);
                }
            }
        });

        ThreadGroup root = Thread.currentThread().getThreadGroup();
        while (root.getParent() != null) {
            root = root.getParent();
        }
        ThreadGroup newRoot = new RootThreadGroup(root);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            final List<ThreadGroup> groups = mirror.java.lang.ThreadGroup.groups.get(root);
            //noinspection SynchronizationOnLocalVariableOrMethodParameter
            synchronized (groups) {
                List<ThreadGroup> newGroups = new ArrayList<>(groups);
                newGroups.remove(newRoot);
                mirror.java.lang.ThreadGroup.groups.set(newRoot, newGroups);
                groups.clear();
                groups.add(newRoot);
                mirror.java.lang.ThreadGroup.groups.set(root, groups);
                for (ThreadGroup group : newGroups) {
                    if (group == newRoot) {
                        continue;
                    }
                    mirror.java.lang.ThreadGroup.parent.set(group, newRoot);
                }
            }
        } else {
            final ThreadGroup[] groups = ThreadGroupN.groups.get(root);
            //noinspection SynchronizationOnLocalVariableOrMethodParameter
            synchronized (groups) {
                ThreadGroup[] newGroups = groups.clone();
                ThreadGroupN.groups.set(newRoot, newGroups);
                ThreadGroupN.groups.set(root, new ThreadGroup[]{newRoot});
                for (Object group : newGroups) {
                    if (group == newRoot) {
                        continue;
                    }
                    ThreadGroupN.parent.set(group, newRoot);
                }
                ThreadGroupN.ngroups.set(root, 1);
            }
        }
    }

    @SuppressLint("SdCardPath")
    private void startIOUniformer() {
        ApplicationInfo info = mBoundApplication.appInfo;
        int userId = VUserHandle.myUserId();
        String wifiMacAddressFile = deviceInfo.getWifiFile(userId).getPath();
        NativeEngine.redirectDirectory("/sys/class/net/wlan0/address", wifiMacAddressFile);
        NativeEngine.redirectDirectory("/sys/class/net/eth0/address", wifiMacAddressFile);
        NativeEngine.redirectDirectory("/sys/class/net/wifi/address", wifiMacAddressFile);

        // Directory rules are first-match. Resolve the legacy lib aliases before
        // the parent data directory, including on a pre-existing clone.
        String templateLib = VEnvironment.getAppLibDirectory(info.packageName).getAbsolutePath();
        String libPath = (info.flags & ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS) != 0
                && info.nativeLibraryDir != null && new File(info.nativeLibraryDir).isDirectory()
                ? info.nativeLibraryDir : templateLib;
        File dataUserLib = new File(info.dataDir, "lib");
        NativeEngine.redirectDirectory(dataUserLib.getAbsolutePath(), libPath);
        NativeEngine.redirectDirectory("/data/data/" + info.packageName + "/lib/", libPath);
        NativeEngine.redirectDirectory("/data/user/0/" + info.packageName + "/lib/", libPath);
        NativeEngine.redirectDirectory("/data/data/" + info.packageName, info.dataDir);
        NativeEngine.redirectDirectory("/data/user/0/" + info.packageName, info.dataDir);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            NativeEngine.redirectDirectory("/data/user_de/0/" + info.packageName, info.dataDir);
        }
        if (!dataUserLib.exists()) {
            try {
                // Never persist a symlink outside of virtual storage.
                Os.symlink(templateLib, dataUserLib.getPath());
            } catch (ErrnoException e) {
                VLog.w(TAG, "symlink error", e);
            }
        }

        try {
            setupVirtualStorage(info, userId);
        } catch (Throwable e) {
            if (VASettings.ENABLE_SELECTED_PHOTOS) {
                throw new IllegalStateException("Selected-photo storage could not be isolated", e);
            }
            VLog.w(TAG, "setupVirtualStorage failed, skipping storage redirect", e);
        }

        NativeEngine.enableIORedirect();
    }

    private void setupVirtualStorage(ApplicationInfo info, int userId) {
        if (VASettings.ENABLE_SELECTED_PHOTOS) {
            // CloneBox: never whitelist the real DCIM/Pictures as upstream does.
            File storage = com.lody.virtual.client.hook.providers.SelectedPhotoAccess.storage(
                    VirtualCore.get().getContext(), userId);
            if (!storage.isDirectory() && !storage.mkdirs()) {
                throw new IllegalStateException("Cannot create selected-photo storage");
            }
            File pictures = new File(storage, "Pictures");
            if (!pictures.isDirectory() && !pictures.mkdirs()) {
                throw new IllegalStateException("Cannot create selected-photo directory");
            }
            HashSet<String> roots = getMountPoints();
            roots.add(Environment.getExternalStorageDirectory().getAbsolutePath());
            roots.add("/storage/emulated/0");
            roots.add("/mnt/runtime/default/emulated/0");
            roots.add("/mnt/runtime/read/emulated/0");
            roots.add("/mnt/runtime/write/emulated/0");
            NativeEngine.whitelist(storage.getAbsolutePath(), true);
            for (String root : roots) NativeEngine.redirectDirectory(root, storage.getAbsolutePath());
            return;
        }
        VirtualStorageManager vsManager = VirtualStorageManager.get();
        boolean enable = vsManager.isVirtualStorageEnable(info.packageName, userId);
        // Android 11, force enable storage redirect.
        if (!enable && !(Build.VERSION.SDK_INT >= 30)) {
            // There are lots of situation to deal, I am tired, disable it now.
            // such as: FileProvider.
            return;
        }

        File vsDir = VEnvironment.getVirtualStorageDir(info.packageName, userId);
        if (vsDir == null || !vsDir.exists() || !vsDir.isDirectory()) {
            VLog.w(TAG, "Virtual storage directory unavailable: " + (vsDir != null ? vsDir.getPath() : "null")
                    + " — storage redirect disabled for " + info.packageName);
            return;
        }
        VLog.i(TAG, "Virtual storage for " + info.packageName + ": " + vsDir.getPath());

        HashSet<String> storageRoots = getMountPoints();
        storageRoots.add(Environment.getExternalStorageDirectory().getAbsolutePath());

        Set<String> whiteList = new HashSet<>();
        whiteList.add(Environment.DIRECTORY_PODCASTS);
        whiteList.add(Environment.DIRECTORY_RINGTONES);
        whiteList.add(Environment.DIRECTORY_ALARMS);
        whiteList.add(Environment.DIRECTORY_NOTIFICATIONS);
        whiteList.add(Environment.DIRECTORY_PICTURES);
        whiteList.add(Environment.DIRECTORY_MOVIES);
        whiteList.add(Environment.DIRECTORY_DOWNLOADS);
        whiteList.add(Environment.DIRECTORY_DCIM);
        // Android 11, do not tryna fetch this directory directly or crash.
        // See docs below...
        if (Build.VERSION.SDK_INT < 30) {
            whiteList.add("Android/obb");
        }
        if (Build.VERSION.SDK_INT >= 19) {
            whiteList.add(Environment.DIRECTORY_DOCUMENTS);
        }

        // ensure virtual storage white directory exists.
        for (String whiteDir : whiteList) {
            File originalDir = new File(Environment.getExternalStorageDirectory(), whiteDir);
            File virtualDir = new File(vsDir, whiteDir);
            if (!originalDir.exists()) {
                continue;
            }
            //noinspection ResultOfMethodCallIgnored
            virtualDir.mkdirs();
        }

        String vsPath = vsDir.getAbsolutePath();
        NativeEngine.whitelist(vsPath, true);
        String privatePath = VEnvironment.getVirtualPrivateStorageDir(userId).getAbsolutePath();
        NativeEngine.whitelist(privatePath, true);

        for (String storageRoot : storageRoots) {
            for (String whiteDir : whiteList) {
                // white list, do not redirect
                String whitePath = new File(storageRoot, whiteDir).getAbsolutePath();
                NativeEngine.whitelist(whitePath, true);
            }

            // Android 11 -> see https://developer.android.com/training/data-storage#scoped-storage
            // 安卓11 打开这个链接看看 https://developer.android.google.cn/training/data-storage#scoped-storage
            // see https://android-opengrok.bangnimang.net/android-11.0.0_r8/xref/frameworks/base/core/java/android/os/Environment.java
            // redirect xxx/Android/data/ -> /xxx/Android/data/<host>/virtual/<user>
            NativeEngine.redirectDirectory(new File(storageRoot, "Android/data/").getAbsolutePath(), privatePath);
            // redirect xxx/Android/obb/ -> /xxx/Android/data/<host>/virtual/<user>
            NativeEngine.redirectDirectory(new File(storageRoot, "Android/obb/").getAbsolutePath(), privatePath);
            // redirect /sdcard/ -> vsdcard
            NativeEngine.redirectDirectory(storageRoot, vsPath);
        }
    }

    @SuppressLint("SdCardPath")
    private HashSet<String> getMountPoints() {
        HashSet<String> mountPoints = new HashSet<>(3);
        mountPoints.add("/mnt/sdcard/");
        mountPoints.add("/sdcard/");
        // Redmi 10X Pro, Pixel 5... More mount points?
        // 1@die.lu
        mountPoints.add("/storage/self/primary/");
        String[] points = StorageManagerCompat.getAllPoints(VirtualCore.get().getContext());
        if (points != null) {
            Collections.addAll(mountPoints, points);
        }
        return mountPoints;

    }

    private Context createPackageContext(String packageName) {
        try {
            Context hostContext = VirtualCore.get().getContext();
            return hostContext.createPackageContext(packageName, Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
        } catch (PackageManager.NameNotFoundException e) {
            e.printStackTrace();
            VirtualRuntime.crash(new RemoteException());
        }
        throw new RuntimeException();
    }

    private Object fixBoundApp(AppBindData data) {
        Object thread = VirtualCore.mainThread();
        Object boundApp = mirror.android.app.ActivityThread.mBoundApplication.get(thread);
        mirror.android.app.ActivityThread.AppBindData.appInfo.set(boundApp, data.appInfo);
        mirror.android.app.ActivityThread.AppBindData.processName.set(boundApp, data.processName);
        mirror.android.app.ActivityThread.AppBindData.instrumentationName.set(
                boundApp,
                new ComponentName(data.appInfo.packageName, Instrumentation.class.getName())
        );
        ActivityThread.AppBindData.providers.set(boundApp, data.providers);
        return boundApp;
    }

    private void installContentProviders(Context app, List<ProviderInfo> providers) {
        long origId = Binder.clearCallingIdentity();
        Object mainThread = VirtualCore.mainThread();
        try {
            for (ProviderInfo cpi : providers) {
                try {
                    ActivityThread.installProvider(mainThread, app, cpi, null);
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
        } finally {
            Binder.restoreCallingIdentity(origId);
        }
    }

    @Override
    public IBinder acquireProviderClient(ProviderInfo info) {
        ConditionVariable pending = mTempLock;
        if (pending != null && Looper.myLooper() != Looper.getMainLooper()) pending.block();
        if (!isBound()) {
            VClientImpl.get().bindApplication(info.packageName, info.processName);
        }
        IInterface provider = null;
        String[] authorities = info.authority.split(";");
        String authority = authorities.length == 0 ? info.authority : authorities[0];
        ContentResolver resolver = VirtualCore.get().getContext().getContentResolver();
        ContentProviderClient client = null;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                client = resolver.acquireUnstableContentProviderClient(authority);
            } else {
                client = resolver.acquireContentProviderClient(authority);
            }
        } catch (Throwable e) {
            VLog.e(TAG, "", e);
        }
        if (client != null) {
            provider = mirror.android.content.ContentProviderClient.mContentProvider.get(client);
            client.release();
        }
        return provider != null ? provider.asBinder() : null;
    }

    private void fixInstalledProviders() {
        clearSettingProvider();
        Map clientMap = ActivityThread.mProviderMap.get(VirtualCore.mainThread());
        for (Object clientRecord : clientMap.values()) {
            if (BuildCompat.isOreo()) {
                IInterface provider = ActivityThread.ProviderClientRecordJB.mProvider.get(clientRecord);
                Object holder = ActivityThread.ProviderClientRecordJB.mHolder.get(clientRecord);
                if (holder == null) {
                    continue;
                }
                ProviderInfo info = ContentProviderHolderOreo.info.get(holder);
                if (!info.authority.startsWith(VASettings.STUB_CP_AUTHORITY)) {
                    provider = ProviderHook.createProxy(true, info.authority, provider);
                    ActivityThread.ProviderClientRecordJB.mProvider.set(clientRecord, provider);
                    ContentProviderHolderOreo.provider.set(holder, provider);
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                IInterface provider = ActivityThread.ProviderClientRecordJB.mProvider.get(clientRecord);
                Object holder = ActivityThread.ProviderClientRecordJB.mHolder.get(clientRecord);
                if (holder == null) {
                    continue;
                }
                ProviderInfo info = IActivityManager.ContentProviderHolder.info.get(holder);
                if (!info.authority.startsWith(VASettings.STUB_CP_AUTHORITY)) {
                    provider = ProviderHook.createProxy(true, info.authority, provider);
                    ActivityThread.ProviderClientRecordJB.mProvider.set(clientRecord, provider);
                    IActivityManager.ContentProviderHolder.provider.set(holder, provider);
                }
            } else {
                String authority = ActivityThread.ProviderClientRecord.mName.get(clientRecord);
                IInterface provider = ActivityThread.ProviderClientRecord.mProvider.get(clientRecord);
                if (provider != null && !authority.startsWith(VASettings.STUB_CP_AUTHORITY)) {
                    provider = ProviderHook.createProxy(true, authority, provider);
                    ActivityThread.ProviderClientRecord.mProvider.set(clientRecord, provider);
                }
            }
        }

    }

    private void clearSettingProvider() {
        Object cache;
        cache = Settings.System.sNameValueCache.get();
        if (cache != null) {
            clearContentProvider(cache);
        }
        cache = Settings.Secure.sNameValueCache.get();
        if (cache != null) {
            clearContentProvider(cache);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && Settings.Global.TYPE != null) {
            cache = Settings.Global.sNameValueCache.get();
            if (cache != null) {
                clearContentProvider(cache);
            }
        }
    }

    private static void clearContentProvider(Object cache) {
        if (BuildCompat.isOreo()) {
            Object holder = Settings.NameValueCacheOreo.mProviderHolder.get(cache);
            if (holder != null) {
                Settings.ContentProviderHolder.mContentProvider.set(holder, null);
            }
        } else {
            Settings.NameValueCache.mContentProvider.set(cache, null);
        }
    }

    @Override
    public void finishActivity(IBinder token) {
        VActivityManager.get().finishActivity(token);
    }

    @Override
    public void scheduleNewIntent(String creator, IBinder token, Intent intent) {
        NewIntentData data = new NewIntentData();
        data.creator = creator;
        data.token = token;
        data.intent = intent;
        sendMessage(NEW_INTENT, data);
    }

    @Override
    public void scheduleReceiver(String processName, ComponentName component, Intent intent, PendingResultData resultData) {
        ReceiverData receiverData = new ReceiverData();
        receiverData.resultData = resultData;
        receiverData.intent = intent;
        receiverData.component = component;
        receiverData.processName = processName;
        sendMessage(RECEIVER, receiverData);
    }

    private void handleReceiver(ReceiverData data) {
        BroadcastReceiver.PendingResult result = data.resultData.build();
        try {
            if (!isBound()) {
                bindApplication(data.component.getPackageName(), data.processName);
            }
            Context context = mInitialApplication.getBaseContext();
            Context receiverContext = ContextImpl.getReceiverRestrictedContext.call(context);
            String className = data.component.getClassName();
            BroadcastReceiver receiver = (BroadcastReceiver) context.getClassLoader().loadClass(className).newInstance();
            mirror.android.content.BroadcastReceiver.setPendingResult.call(receiver, result);
            data.intent.setExtrasClassLoader(context.getClassLoader());
            if (data.intent.getComponent() == null) {
                data.intent.setComponent(data.component);
            }
            receiver.onReceive(receiverContext, data.intent);
            if (mirror.android.content.BroadcastReceiver.getPendingResult.call(receiver) != null) {
                result.finish();
            }
        } catch (Exception e) {
            // must be this for misjudge of anti-virus!!
            throw new RuntimeException(String.format("Unable to start receiver: %s ", data.component), e);
        }
        VActivityManager.get().broadcastFinish(data.resultData);
    }

    @Override
    public IBinder createProxyService(ComponentName component, IBinder binder) {
        return ProxyServiceFactory.getProxyService(getCurrentApplication(), component, binder);
    }

    @Override
    public String getDebugInfo() {
        return "process : " + VirtualRuntime.getProcessName() + "\n" +
                "initialPkg : " + VirtualRuntime.getInitialPackageName() + "\n" +
                "vuid : " + vuid;
    }

    private static class RootThreadGroup extends ThreadGroup {

        RootThreadGroup(ThreadGroup parent) {
            super(parent, "VA-Root");
        }

        @Override
        public void uncaughtException(Thread t, Throwable e) {
            CrashHandler handler = VClientImpl.gClient.crashHandler;
            if (handler != null) {
                handler.handleUncaughtException(t, e);
            } else {
                VLog.e("uncaught", e);
                System.exit(0);
            }
        }
    }

    private final class NewIntentData {
        String creator;
        IBinder token;
        Intent intent;
    }

    private final class AppBindData {
        String processName;
        ApplicationInfo appInfo;
        List<ProviderInfo> providers;
        Object info;
    }

    private final class ReceiverData {
        PendingResultData resultData;
        Intent intent;
        ComponentName component;
        String processName;
    }

    private class H extends Handler {

        private H() {
            super(Looper.getMainLooper());
        }

        @Override
        public void handleMessage(Message msg) {
            switch (msg.what) {
                case NEW_INTENT: {
                    handleNewIntent((NewIntentData) msg.obj);
                }
                break;
                case RECEIVER: {
                    handleReceiver((ReceiverData) msg.obj);
                }
            }
        }
    }
}
