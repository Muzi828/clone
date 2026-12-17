"""Stage only the Android Java container from a known BlackBoxReborn tree."""
import io
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET
import zipfile
import notification_adapt
import visibility_adapt

BASE = Path(__file__).resolve().parent
ROOT = BASE.parents[1]
UPSTREAM = ROOT / "build/engine-bbr"
PIN = "7d0a947e26de762cc096037ad6fab4565bc57a0d"
OUT = BASE / "build/selected"
CORE = "Bcore/src/main/"
archive = subprocess.check_output([
    "git", "-C", UPSTREAM, "archive", "--format=zip", PIN, "LICENSE",
    CORE + "java", CORE + "res", CORE + "aidl", CORE + "AndroidManifest.xml",
    "compiler/src/main/java", "black-reflection/src/main/java",
])
sources = zipfile.ZipFile(io.BytesIO(archive))
written = set()

def write(name, data):
    dest = OUT / name
    assert dest.resolve().is_relative_to(OUT.resolve())
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_bytes(data)
    written.add(dest)

def cut(text, start, end, new=""):
    i = text.index(start)
    return text[:i] + new + text[text.index(end, i):]

omit = {
    "SimpleCrashFix", "StackTraceFilter", "SocialMediaAppCrashPrevention",
    "DexCrashPrevention", "NativeCrashPrevention", "CrashMonitor", "LogSender",
    "ShellUtils", "NativeCore", "AntiVirtualDetectProxy", "UIDSpoofingHelper",
    "IMiuiSecurityManagerProxy", "IJobServiceProxy", "IAppOpsManagerProxy",
    "IVpnManagerProxy", "ILocationManagerProxy", "IAccountManagerProxy", "IFingerprintManagerProxy",
    # Keep Android's volume roots intact for Environment.isExternalStorageRemovable().
    "IStorageManagerProxy", "NetworkPermissionCompat",
    # Virtual IDs index guest data only. Android checks the real process UID
    # when WebView decides whether its network loader is allowed to run.
    "OsStub", "IConnectivityManagerProxy", "IDnsResolverProxy",
    # Use GuestWifi to withhold radio identifiers on cards with location protection.
    "IWifiManagerProxy", "IWifiScannerProxy",
}

def adapt(name, text):
    if name in ("IPackageManagerProxy", "IPermissionManagerProxy"):
        # PackageManager and Context should both check the running component,
        # never the separately installed original application's grants.
        pkg_index = 1 if name == "IPackageManagerProxy" else 0
        hook = """
    @top.niunaijun.blackbox.fake.hook.ProxyMethod("checkPermission")
    public static class GuestLocationCheck extends top.niunaijun.blackbox.fake.hook.MethodHook {
        @Override
        protected Object hook(Object who, java.lang.reflect.Method method, Object[] args) throws Throwable {
            int pkgIndex = PACKAGE_INDEX;
            if (args != null && args.length >= 2 && args[1 - pkgIndex] instanceof String permission
                    && (android.Manifest.permission.ACCESS_COARSE_LOCATION.equals(permission)
                    || android.Manifest.permission.ACCESS_FINE_LOCATION.equals(permission)
                    || android.Manifest.permission.ACCESS_BACKGROUND_LOCATION.equals(permission))) {
                top.niunaijun.blackbox.entity.AppConfig guest =
                        top.niunaijun.blackbox.app.BActivityThread.getAppConfig();
                if (guest != null && guest.packageName != null && guest.packageName.equals(args[pkgIndex])) {
                    if (top.niunaijun.blackbox.app.BActivityThread.missingNetworkPermission(permission))
                        return android.content.pm.PackageManager.PERMISSION_DENIED;
                    args[pkgIndex] = top.niunaijun.blackbox.BlackBoxCore.getHostPkg();
                }
            }
            return method.invoke(who, args);
        }
    }
""".replace("PACKAGE_INDEX", str(pkg_index))
        text = text[:text.rindex("}")] + hook + "}\n"
    if name == "HookManager":
        marker = "            addInjector(new ITelephonyManagerProxy());"
        assert text.count(marker) == 1
        text = text.replace(marker, marker + """
            if (BlackBoxCore.get().isBlackProcess())
                addInjector(new top.niunaijun.blackbox.GuestWifi());""")
    elif name == "ITelephonyManagerProxy":
        # The upstream radio hooks use a separate, unused global virtual-location
        # store and can return the phone's cells when this card has a fixed point.
        text = cut(text, '    @ProxyMethod("getCellLocation")', '    @ProxyMethod("getNetworkOperator")', """
    @top.niunaijun.blackbox.fake.hook.ProxyMethods({"getCellLocation", "getAllCellInfo",
            "getNeighboringCellInfo", "requestCellInfoUpdate", "requestCellInfoUpdateWithWorkSource"})
    public static class RadioLocation extends MethodHook {
        @Override protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            top.niunaijun.blackbox.LocationDiagnostics.observe(
                    top.niunaijun.blackbox.LocationDiagnostics.Source.CELLS);
            if (top.niunaijun.blackbox.GuestLocation.limitRadioLocation()) {
                if (List.class.isAssignableFrom(method.getReturnType())) return java.util.Collections.emptyList();
                if (method.getName().startsWith("requestCellInfoUpdate") && args != null) {
                    Class<?>[] types = method.getParameterTypes();
                    for (int i = 0; i < types.length; i++) {
                        if (args[i] != null && types[i].getSimpleName().equals("ICellInfoCallback")) {
                            types[i].getMethod("onCellInfo", List.class).invoke(args[i], java.util.Collections.emptyList());
                            return null;
                        }
                    }
                }
                // TelephonyManager dereferences a returned CellIdentity unconditionally.
                // Its public API translates an unavailable service into a null CellLocation.
                throw new android.os.RemoteException("Cell location unavailable");
            }
            try { return method.invoke(who, args); }
            catch (InvocationTargetException failure) { throw failure.getCause(); }
        }
    }

""")
        text = text[:text.index('    @ProxyMethod("getNeighboringCellInfo")')] + "}\n"
    elif name == "BlackBoxCore":
        text = cut(text, "    static {", "    private ProcessType mProcessType;")
        text = cut(text, "    private void startLogcat()", "    private static String getProcessName(")
        text = cut(text, "    public static void installSystemHooks()", "    private static void ensureProperInitialization()",
                   """    private void setEssentialProperties(Context context, ClientConfiguration config) {
        // The isolated host only needs Android framework reflection for the container.
        org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions("Landroid/", "Ldalvik/", "Lcom/android/");
    }
""")
        text = cut(text, "            try {\n                NativeCore.init(", "            try {\n                ServiceManager.initBlackManager();")
        text = text[:text.index("    public interface LogSendListener")] + "}\n"
        text = text.replace("import me.weishu.reflection.Reflection;", "")
        for call in ("startLogcat();", "initVpnService();", "installSystemHooks();"):
            text = text.replace(call, "")
    elif name == "ProcessRecord":
        marker = "public class ProcessRecord extends Binder {"
        assert text.count(marker) == 1
        text = text.replace(marker, marker + """
    @Override protected boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags)
            throws android.os.RemoteException {
        if (!top.niunaijun.blackbox.BuildConfig.ROUTE_DIAGNOSTICS
                || code != top.niunaijun.blackbox.LocationDiagnostics.ROUTE_EVENT)
            return super.onTransact(code, data, reply, flags);
        if (reply == null || Binder.getCallingUid() != Process.myUid() || Binder.getCallingPid() != pid
                || pid <= 0 || data.dataAvail() != 8 || bActivityThread == null
                || !bActivityThread.asBinder().isBinderAlive()) return false;
        top.niunaijun.blackbox.LocationDiagnostics.received(data.readInt(), data.readInt());
        reply.writeNoException();
        return true;
    }
""")
    elif name == "AppServiceDispatcher":
        # Observe public SDK service lifecycle categories only. Leave the
        # service's inputs, results and connection binder untouched.
        for marker, after in [
            ('        Service service = getOrCreateService(serviceRecord);',
             '        top.niunaijun.blackbox.LocationDiagnostics.service(serviceInfo, service == null ? 0 : 1);'),
            ('            IBinder iBinder = service.onBind(intent);',
             '            top.niunaijun.blackbox.LocationDiagnostics.service(serviceInfo, iBinder == null ? 2 : 3);'),
            ('        record.setStartId(stubRecord.mStartId);',
             '        top.niunaijun.blackbox.LocationDiagnostics.service(stubRecord.mServiceInfo, 4);')]:
            assert text.count(marker) == 1, marker
            text = text.replace(marker, marker + "\n" + after)
    elif name == "BActivityThread":
        text = text.replace("NativeCore.init(Build.VERSION.SDK_INT);", "")
        # Keep declarations local to the bound guest. Querying PackageManager
        # recursively from inside a permission check can deadlock at startup.
        marker = "    private AppBindData mBoundApplication;"
        assert text.count(marker) == 1
        text = text.replace(marker, marker + """
    private static volatile java.util.List<String> networkDeclarations;

    public static boolean missingNetworkPermission(String permission) {
        java.util.List<String> declared = networkDeclarations;
        if (android.Manifest.permission.ACCESS_BACKGROUND_LOCATION.equals(permission)) {
            AppConfig app = getAppConfig();
            return app == null || declared == null || !declared.contains(permission)
                    || !top.niunaijun.blackbox.GuestAccess.background(app.packageName, app.userId);
        }
        if (android.Manifest.permission.ACCESS_COARSE_LOCATION.equals(permission)
                || android.Manifest.permission.ACCESS_FINE_LOCATION.equals(permission)) {
            top.niunaijun.blackbox.LocationDiagnostics.observe(
                    top.niunaijun.blackbox.LocationDiagnostics.Source.PERMISSION);
            AppConfig app = getAppConfig();
            return app == null || declared == null || !declared.contains(permission)
                    || !top.niunaijun.blackbox.GuestAccess.location(app.packageName, app.userId);
        }
        if (declared != null && (android.Manifest.permission.QUERY_ALL_PACKAGES.equals(permission)
                || "com.android.permission.GET_INSTALLED_APPS".equals(permission))) {
            AppConfig app = getAppConfig();
            return app == null || !declared.contains(permission)
                    || !top.niunaijun.blackbox.GuestAccess.apps(app.packageName, app.userId);
        }
        return declared != null && (android.Manifest.permission.INTERNET.equals(permission)
                || android.Manifest.permission.ACCESS_WIFI_STATE.equals(permission)
                || android.Manifest.permission.ACCESS_NETWORK_STATE.equals(permission))
                && !declared.contains(permission);
    }
""")
        marker = "getPackageInfo(packageName, PackageManager.GET_PROVIDERS, BActivityThread.getUserId());"
        assert text.count(marker) == 1
        text = text.replace(marker, """getPackageInfo(packageName,
                PackageManager.GET_PROVIDERS | PackageManager.GET_PERMISSIONS, BActivityThread.getUserId());
        networkDeclarations = packageInfo.requestedPermissions == null
                ? java.util.Collections.emptyList() : Arrays.asList(packageInfo.requestedPermissions.clone());""")
        # Do not silently substitute a generic Application if the declared one fails.
        text = cut(text, "            try {\n                application = BRLoadedApk",
                   "            mInitialApplication = application;",
                   """            application = BRLoadedApk.get(loadedApk).makeApplication(false, null);
            if (application == null) throw new IllegalStateException("Application creation failed");
""")
        # Initialize all declared providers normally.
        text = cut(text, "            // Skip known anti-virtual", "            ClassLoader classLoader = application.getClassLoader();")
        text = cut(text, "    private static boolean isAntiDetectProvider(", "    private void setApplication(")
        text = cut(text, "                    // Skip known anti-virtual", "                    if (processName.equals(providerInfo.processName)")
        # Dispatch on the guest main thread. The legacy ActivityThread
        # handleNewIntent(IBinder, List) signature no longer exists. Never
        # wait for the UI thread while the service holds its task lock.
        text = cut(text, "    public void finishActivity(final IBinder token)",
                   "    public void scheduleReceiver(ReceiverData data)", """
    public void finishActivity(final IBinder token) {
        mH.post(() -> {
            Activity activity = liveActivity(token);
            if (activity != null) activity.finish();
        });
    }

    private static Activity liveActivity(IBinder token) {
        Object client = BRActivityThread.get(BlackBoxCore.mainThread()).mActivities().get(token);
        if (client == null) return null;
        Activity activity = BRActivityThreadActivityClientRecord.get(client).activity();
        return activity == null || activity.isFinishing() || activity.isDestroyed() ? null : activity;
    }

    @Override
    public void handleNewIntent(final IBinder token, final Intent intent) {
        mH.post(() -> {
            Activity activity = liveActivity(token);
            if (activity == null) return;
            intent.setExtrasClassLoader(activity.getClassLoader());
            AppInstrumentation.get().callActivityOnNewIntent(activity, intent);
        });
    }

    @Override
""")
    elif name == "IOCore":
        text = text.replace("NativeCore.addIORule(origPath, redirectPath);", "")
        text = text[:text.index("    public void enableRedirect(Context context)")] + "    public void enableRedirect(Context context) {}\n}\n"
    elif name == "BPackageManager":
        text = text.replace("return createFallbackLaunchIntent(packageName);", "return null;")
        text = text.replace("return isInstalledFallback(packageName);", "return false;")
        text = text.replace("Using fallback launch intent for ", "Declining host launch for ")
        text = text.replace("Using fallback isInstalled check for ", "Declining host lookup for ")
        text = cut(text, "        Intent intent = new Intent(intentToResolve);",
                   "    private Intent createFallbackLaunchIntent", """
        for (ResolveInfo match : ris) {
            android.content.pm.ActivityInfo info = match.activityInfo;
            if (info == null || !info.enabled || !info.exported || !packageName.equals(info.packageName)
                    || info.applicationInfo == null || !info.applicationInfo.enabled) continue;
            android.util.Log.i("CloneBoxBBR", "launcher=" + info.name);
            return new Intent(intentToResolve).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .setClassName(info.packageName, info.name);
        }
        return null;
    }

""")
    elif name == "PackageManagerCompat":
        text = text.replace("        ActivityInfo ai = new ActivityInfo(a.info);", """
        if ((flags & android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS) == 0
                && (!a.info.enabled || !a.info.applicationInfo.enabled)) return null;
        ActivityInfo ai = new ActivityInfo(a.info);""")
        text = text.replace("res[num++] = generateActivityInfo(a, flags, state, userId);",
                            "ActivityInfo item = generateActivityInfo(a, flags, state, userId);\n"
                            "                    if (item != null) res[num++] = item;")
    elif name == "ComponentResolver":
        text = text.replace("PackageManagerCompat.generateActivityInfo(activity, mFlags, ps.readUserState(userId), userId);",
                            "PackageManagerCompat.generateActivityInfo(activity, mFlags, ps.readUserState(userId), userId);\n"
                            "            if (ai == null) return null;")
    elif name == "IActivityManagerProxy":
        # Both calls carry (permission, pid, uid). Keep Android's deviceId
        # argument intact, and never turn a system denial into a grant.
        text = cut(text, '    @ProxyMethod("checkPermission")', '    @ProxyMethod("setTaskDescription")', """
    @top.niunaijun.blackbox.fake.hook.ProxyMethods({"checkPermission", "checkPermissionForDevice"})
    public static class CheckPermission extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            if (args != null && args.length >= 3 && args[0] instanceof String permission
                    && args[1] instanceof Integer pid && pid == android.os.Process.myPid()
                    && args[2] instanceof Integer uid && uid == android.os.Process.myUid()
                    && BActivityThread.missingNetworkPermission(permission)) {
                return PackageManager.PERMISSION_DENIED;
            }
            return method.invoke(who, args);
        }
    }

""")
        # Chromium's isolated renderer belongs to Android's selected WebView
        # provider. Its connection/session must be delivered by the platform.
        # The generic guest proxy only handles the old 3-argument callback.
        marker = "    public static Object BindServiceCommon(Object who, Method method, Object[] args,int callingPackageIndex) throws Throwable {"
        assert text.count(marker) == 1
        text = text.replace(marker, """
    private static boolean systemRenderer(Intent intent) {
        ComponentName component = intent == null ? null : intent.getComponent();
        if (component == null || !component.getClassName().contains("SandboxedProcessService")) return false;
        android.content.pm.PackageInfo provider = android.webkit.WebView.getCurrentWebViewPackage();
        return provider != null && component.getPackageName().equals(provider.packageName);
    }
""" + marker + """
        if (systemRenderer((Intent) args[2])) {
            args[callingPackageIndex] = BlackBoxCore.getHostPkg();
            if (top.niunaijun.blackbox.BuildConfig.DEBUG)
                android.util.Log.i("CloneBoxService", "Platform WebView connection");
            return method.invoke(who, args);
        }
        if (args[2] instanceof Intent binding && binding.getComponent() != null)
            top.niunaijun.blackbox.LocationDiagnostics.request(binding.getComponent());
        if ("bindIsolatedService".equals(method.getName())) args[6] = null;
""")
        text = text.replace("            args[6] = null;\n            return BindServiceCommon",
                            "            return BindServiceCommon")
    elif name == "ActivityManagerCommonProxy":
        marker = '            Slog.d(TAG, "Hook in : " + intent);'
        assert text.count(marker) == 1
        text = text.replace(marker, """
            Intent page = top.niunaijun.blackbox.GuestAccess.settings(intent);
            if (page != null) {
                for (int i = 0; i < args.length; i++) if (args[i] == intent) args[i] = page;
                return method.invoke(who, args);
            }
""")
    elif name == "IPackageManagerProxy":
        # Let Android resolve permission checks and requests. The upstream
        # substitute returns grants for several unrelated permissions.
        text = cut(text, '        addMethodHook(new ValueMethodProxy("addOnPermissionsChangeListener"',
                   '        addMethodHook(new DisableIconLoading());')
        text = text.replace("        addMethodHook(new XiaomiSecurityBypass());", "")
        text = cut(text, '    @ProxyMethod("checkPermission")', '    @ProxyMethod("getDrawable")')
        text = cut(text, "    private static boolean isStorageOrMediaPermission(", '    @ProxyMethod("setSplashScreenTheme")')
        # PackageInfo.GET_PERMISSIONS also has per-declaration grant flags.
        # Never use the grants of the original, separately installed application.
        text = cut(text, '                if (packageInfo.requestedPermissions != null && packageInfo.requestedPermissionsFlags != null)',
                   '                return packageInfo;', """
                top.niunaijun.blackbox.GuestAccess.reflectGrants(packageInfo);
""")
    elif name == "ActivityStack":
        # Same-task navigation does not need permission to reorder system tasks.
        text = text.replace("        mAms.moveTaskToFront(taskRecord.id, 0);", """
        if (sourceRecord == null && newTask && !clearTask && !clearTop
                && TaskNavigation.resumeLauncher(mAms, taskRecord, userId, intent)) return 0;
        if (sourceTask != taskRecord && BlackBoxCore.getContext().checkSelfPermission(
                android.Manifest.permission.REORDER_TASKS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            mAms.moveTaskToFront(taskRecord.id, 0);
        }""")
        text = text.replace("            case ActivityInfo.LAUNCH_SINGLE_TASK:",
                            "            case ActivityInfo.LAUNCH_SINGLE_INSTANCE_PER_TASK:\n"
                            "            case ActivityInfo.LAUNCH_SINGLE_TASK:")
        # The original only marked records as finished and silently swallowed
        # some requests. Reuse a live instance in this task, or start a fresh
        # one before closing the old windows. Keep caller token/thread paired.
        text = cut(text, "        boolean notStartToFront = false;",
                   "    private Intent startActivityProcess(", """
        boolean replaceTask = newTask && clearTask;
        TaskNavigation navigation = new TaskNavigation(taskRecord, userId, activityInfo,
                replaceTask, clearTop, singleTop);
        if (navigation.deliver(intent)) return 0;
        ActivityRecord caller = sourceRecord;
        if (caller == null || caller.finished) caller = taskRecord.getTopActivityRecord();
        int status;
        if (replaceTask || caller == null) {
            status = startActivityInNewTaskLocked(userId, intent, activityInfo, null, launchModeFlags);
        } else {
            status = startActivityInSourceTask(intent, resolvedType, caller.token, resultWho, requestCode,
                    flags, options, userId, caller, activityInfo, launchModeFlags);
        }
        if (status >= 0) navigation.finishPrevious();
        return status;
    }

""")
        text = cut(text, "    private void finishAllActivity(", "    ActivityRecord newActivityRecord(")
        text = cut(text, "    private ActivityRecord findActivityRecordByComponentName(",
                   "    private ActivityRecord findActivityRecordByToken(")
        # Do not retire existing windows if the replacement could not start.
        text = cut(text, "            BRIActivityManager.get(BRActivityManagerNative.get().getDefault()).startActivity(",
                   "    private ActivityRecord getTopActivityRecord()", """
            Integer result = BRIActivityManager.get(BRActivityManagerNative.get().getDefault())
                    .startActivity(appThread, BlackBoxCore.getHostPkg(), intent, resolvedType, resultTo,
                            resultWho, requestCode, flags, null, options);
            return result == null ? -1 : result;
        } catch (RuntimeException failure) {
            return -1;
        }
    }

""")
    elif name == "Settings" and "reInstallBySystem(" in text:
        # During an original APK upgrade only the parsed metadata is new.
        # The original settings still own the card's user state. If mExtras
        # points at the temporary parser object the launcher disappears until
        # the server next reloads its on-disk settings.
        marker = "                    bPackageSettings.pkg = newPkg.pkg;"
        assert text.count(marker) == 1
        text = text.replace(marker, marker + "\n                    bPackageSettings.pkg.mExtras = bPackageSettings;")
    elif name == "BPackageManagerService":
        # The alternate parser builds an empty Package on 33+ and drops both
        # baseCodePath and all activity intent filters. Use the full parser.
        text = cut(text, "        // Android 14+ (API 33+): PackageParser", "        try {\n            PackageParser parser =")
        text = text.replace("            return aPackage;", """
            if (aPackage.baseCodePath == null || !new File(aPackage.baseCodePath).getCanonicalFile().equals(
                    new File(file).getCanonicalFile()) || aPackage.activities.isEmpty()) {
                throw new IllegalArgumentException("Incomplete APK metadata");
            }
            android.util.Log.i("CloneBoxBBR", "parsed activities=" + aPackage.activities.size()
                    + " services=" + aPackage.services.size() + " providers=" + aPackage.providers.size()
                    + " receivers=" + aPackage.receivers.size());
            return aPackage;""")
    elif name == "PackageParserCompat":
        text = text.replace("collectCertificates(p, true);", "collectCertificates(p, false);")
    elif name == "BlackBoxSystem":
        text = text.replace("JarManager.getInstance().initializeAsync();", "")
    elif name == "ClientConfiguration":
        text = text[:text.index("    public String getLogSenderChatId()")] + "}\n"
    elif name == "styles":
        text = text.replace("Theme.AppCompat.Light.NoActionBar", "@android:style/Theme.Material.Light.NoActionBar")
    return "\n".join(line for line in text.splitlines() if not any(
        line.startswith("import ") and line.endswith("." + cls + ";")
        or "addInjector(new " + cls + "()" in line for cls in omit)) + "\n"

for src in sources.namelist():
    path = Path(src)
    if path.suffix not in {".java", ".xml", ".aidl", ".png"}:
        continue
    if path.stem in omit or src == CORE + "java/android/location/LocationRequest.java":
        write(src, b"// Not part of the CloneBox lab.\n")
        continue
    if src.endswith("AndroidManifest.xml"):
        continue
    data = sources.read(src)
    if path.stem == "activity_launcher":
        data = re.sub(rb'\s+app:layout_constraint\w+="[^"]+"', b"", data)
        data = data.replace(b"androidx.constraintlayout.widget.ConstraintLayout", b"LinearLayout")
        data = data.replace(b"<LinearLayout ", b'<LinearLayout android:gravity="center" android:orientation="vertical" ')
    if path.suffix == ".java" or path.stem == "styles":
        original = data.decode("utf-8").replace("\r\n", "\n")
        changed = adapt(path.stem, original)
        changed = visibility_adapt.adapt(path.stem, changed)
        changed = notification_adapt.adapt(path.stem, changed)
        if original != changed and path.suffix == ".java":
            changed = "// Modified for CloneBox lab. See tests/blackbox-lab/prepare.py.\n" + changed
        data = changed.encode()
    write(src, data)

android = "http://schemas.android.com/apk/res/android"
ET.register_namespace("android", android)
key = lambda name: "{" + android + "}" + name
root = ET.Element("manifest")
for name in ("INTERNET", "ACCESS_NETWORK_STATE", "ACCESS_WIFI_STATE"):
    ET.SubElement(root, "uses-permission", {key("name"): "android.permission." + name})
queries = ET.SubElement(root, "queries")
ET.SubElement(queries, "package", {key("name"): "com.kyepartner.express"})
app = ET.SubElement(root, "application", {key("name"): ".LabApplication",
                     key("label"): "分身空间 · BlackBox 对照", key("allowBackup"): "false"})
ET.SubElement(app, "activity", {key("name"): ".LabActivity", key("exported"): "true",
              key("permission"): "android.permission.DUMP"})
ET.SubElement(app, "activity", {key("name"): ".AccessActivity", key("exported"): "false",
              key("theme"): "@android:style/Theme.Material.Light.NoActionBar"})
for child in ET.fromstring(sources.read(CORE + "AndroidManifest.xml")).find("application"):
    name = child.get(key("name"), "")
    if name not in {"top.niunaijun.blackbox.core.system.SystemCallProvider", ".fake.provider.FileProvider",
                    ".proxy.ProxyBroadcastReceiver", ".app.LauncherActivity"} and not re.fullmatch(
                    r"\.proxy\.\w+\$P[0-5]", name):
        continue
    child.set(key("exported"), "false")
    for intent in child.findall("intent-filter"):
        child.remove(intent)
    if key("taskAffinity") in child.attrib:
        child.set(key("taskAffinity"), "com.clonebox.bbrlab.launch")
    app.append(child)
ET.indent(root)
write(CORE + "AndroidManifest.xml", ET.tostring(root, encoding="utf-8", xml_declaration=True))
write(CORE + "assets/BlackBoxReborn-LICENSE", sources.read("LICENSE"))
write(CORE + "assets/location-probe.apk", (ROOT / "app/build/device-lab/staged/location-probe.apk").read_bytes())
web_probe = ROOT / "build/webview-probe.apk"
if web_probe.is_file():
    write(CORE + "assets/webview-probe.apk", web_probe.read_bytes())
else:
    (OUT / CORE / "assets/webview-probe.apk").unlink(missing_ok=True)
write("compat-assets/BlackBoxReborn-LICENSE", sources.read("LICENSE"))

# Release component. No lab entry, fixed positions, probe APK or device-control permissions.
app.remove(app.find("activity"))
for permission_name in ("android.permission.POST_NOTIFICATIONS", "android.permission.QUERY_ALL_PACKAGES",
                        "android.permission.ACCESS_COARSE_LOCATION", "android.permission.ACCESS_FINE_LOCATION",
                        "android.permission.ACCESS_BACKGROUND_LOCATION",
                        "com.android.permission.GET_INSTALLED_APPS"):
    root.insert(0, ET.Element("uses-permission", {key("name"): permission_name}))
app.set(key("label"), "分身空间 · 兼容引擎")
for node in app:
    if key("taskAffinity") in node.attrib:
        node.set(key("taskAffinity"), "com.clonebox.compat.launch")
queries.clear()
ET.SubElement(queries, "package", {key("name"): "com.clonebox.app"})
intent = ET.SubElement(queries, "intent")
ET.SubElement(intent, "action", {key("name"): "android.intent.action.MAIN"})
ET.SubElement(intent, "category", {key("name"): "android.intent.category.LAUNCHER"})
permission = "com.clonebox.compat.permission.CONTROL"
root.insert(0, ET.Element("permission", {key("name"): permission, key("protectionLevel"): "signature"}))
ET.SubElement(app, "activity", {key("name"): ".CompatActivity", key("exported"): "true",
              key("permission"): permission, key("excludeFromRecents"): "true",
              key("configChanges"): "orientation|screenSize|keyboardHidden",
              key("theme"): "@android:style/Theme.Translucent.NoTitleBar"})
ET.indent(root)
write("CompatManifest.xml", ET.tostring(root, encoding="utf-8", xml_declaration=True))
unexpected = {p for p in OUT.rglob("*") if p.is_file()} - written
if unexpected:
    raise RuntimeError(f"Unexpected source files: {unexpected}")
