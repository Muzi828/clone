"""Build an isolated source set from the pinned NestSpace container, without its desktop."""
from pathlib import Path
import shutil
import subprocess
import xml.etree.ElementTree as ET

BASE = Path(__file__).resolve().parent
ROOT = BASE.parents[1]
REPO = ROOT / "build/engine-nest"
PIN = "1738a675f0c834c1b2db9a5eba07b522b698dbdf"
if subprocess.check_output(["git", "-C", REPO, "rev-parse", "HEAD"], text=True).strip() != PIN:
    raise RuntimeError("Use the pinned NestSpace checkout")
if subprocess.check_output(["git", "-C", REPO, "status", "--porcelain"], text=True).strip():
    raise RuntimeError("Check out clean upstream sources before staging")

MAIN = REPO / "app/src/main"
NS = Path("com/coke/nestspace")
SRC = MAIN / "java" / NS
OUT = BASE / "build/selected"
OUT.mkdir(parents=True, exist_ok=True)
generated = set()

def copy(src, dest):
    generated.add(dest)
    dest.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(src, dest)

def edit(text, old, new):
    if text.count(old) != 1:
        raise ValueError("Expected exactly one occurrence of " + old)
    return text.replace(old, new)

def cut(text, start, end, replacement=""):
    i = text.index(start)
    return text[:i] + replacement + text[text.index(end, i):]

def adapt(path, text):
    name = path.name
    if name == "NativeEnvironmentBridge.kt":
        # Java/Kotlin container only. No native tracing, runtime patching or code dumps.
        text = cut(text, "    fun ensureLoaded(): Boolean {", "    fun installCrashTrace(",
                   "    fun ensureLoaded(): Boolean = false\n\n")
    elif name == "ContainerSessionFactory.kt":
        # Never repurpose the host's LoadedApk. Use the instance's own framework context.
        text = edit(text, "            TargetApplicationPublisher.applyTargetRuntimeIdentity(spec)", "")
        text = cut(text, "            TargetApplicationPublisher.publishApplicationMetadata(",
                   "            val installedNativeSearchDirectories =")
        text = cut(text, "            // Native runtime loaders may run package checks in JNI_OnLoad",
                   "            val runtimeSpec = spec.toRuntimeApplicationSpec()")
        text = text.replace('appInfo.dataDir = "/data/user/0/${spec.packageName}"',
                            'appInfo.dataDir = dataRoot.absolutePath')
        text = text.replace('appInfo.nativeLibraryDir = exposedNativeLibraryDir',
                            'appInfo.nativeLibraryDir = exposedNativeLibraryDir ?: appInfo.nativeLibraryDir')
        text = cut(text, "            val installedResources = runCatching {",
                   "            ContainerLaunchProgress.advance(LaunchProgressStage.LOADING_RESOURCES)",
                   "            val resources = privateContext.resources\n")
        text = cut(text, "            var loader: ClassLoader = if (externalApplication)",
                   '            Log.d(\n                TAG,\n                "initial class loader=',
                   """            val privateContext = com.coke.nestspace.container.InstalledCode.context(
                checkNotNull(activityThread), appInfo, dataRoot
            )
            val loader = privateContext.classLoader
""")
        text = edit(text, "                base = host.applicationContext,", "                base = privateContext,")
        text = edit(text, "val sharedNativeLibs = NativeLibs.extractIfNeeded(",
                    "val sharedNativeLibs = if (installedNativeLibs != null) null else NativeLibs.extractIfNeeded(")
        text = cut(text, "            loader = withContainerClassLoader(loader) {",
                   '            Log.d(TAG, "session class loader:')
        text = edit(text, "TargetCrashGuard.install()", "// Report normal platform failures")
        text = cut(text, "            if (externalApplication &&\n                NativeEnvironmentBridge.readPropertyForDiagnostics(",
                   "            startupCoordinator.mark(\n                AndroidStartupPhase.APPLICATION_ATTACH",
                   "            val application = attachedApplication\n")
    elif name == "TargetApplicationPublisher.kt":
        text = "// Not used by this build.\n"
    elif name == "ContainerSpecFactory.kt":
        text = edit(text, "        val baseApkPath = app.baseApkPath",
                    """        val installed = if (app.splitApkPaths.isEmpty())
            InstalledCode.matching(context, packageName, app.baseApkPath) else null
        val baseApkPath = installed?.sourceDir ?: app.baseApkPath
        android.util.Log.i("CloneBoxTest", "verified code match=" + (installed != null))""")
        text = edit(text, "installedNativeLibraryDir = null,", "installedNativeLibraryDir = installed?.nativeLibraryDir,")
    elif name == "VirtualInstallLayout.kt":
        text = text[:text.index("        val fingerprint =")] + """
        return VirtualInstallLayout(baseApkPath, baseApkPath, splitApkPaths, splitApkPaths,
            actualNativeLibraryDir, actualNativeLibraryDir)
    }
}
"""
    elif name == "ContainerSession.kt":
        text = cut(text, "                // The target Application may have installed",
                   "                publishAsProcessApplication()")
        text = cut(text, "        // Security SDKs fingerprint", "    /**\n     * Some target libraries",
                   "        publishedLoadedApk = checkNotNull(context.mPackageInfo)\n    }\n\n")
        text = cut(text, "        if (ExternalApplicationBootstrap.lastRealApplication != null) {",
                   "        startupCoordinator.mark(AndroidStartupPhase.READY")
        text = edit(text, "TargetCrashGuard.noteSession(spec.packageName, spec.instanceId, hostContext)", "")
        text = edit(text, "            (bootstrapApplication ?: application).onCreate()",
                    """            com.coke.nestspace.container.InstalledCode.stage("application-create")
            android.app.Instrumentation().callApplicationOnCreate(bootstrapApplication ?: application)
            com.coke.nestspace.container.InstalledCode.stage("application-created")""")
    elif name == "TargetApplicationBootstrap.kt":
        text = text[:text.index("        val applicationSpec =")] + """
        val name = spec.applicationInfo.className?.takeIf(String::isNotBlank)
            ?: android.app.Application::class.java.name
        val guest = context as ContainerContext
        com.coke.nestspace.container.InstalledCode.verifyStorage(guest, File(spec.dataDir))
        val application = android.app.Instrumentation().newApplication(loader, name, context)
        com.coke.nestspace.container.InstalledCode.attach(guest, application)
        return application
    }
}
"""
        text = text.replace("import com.coke.nestspace.container.application.TargetApplicationFactory", "")
    elif name == "ExternalApplicationBootstrap.kt":
        text = """package com.coke.nestspace.container.application
import com.coke.nestspace.container.ContainerLaunchSpec

// This build uses only the declared manifest Application and Android's normal initialization.
internal object ExternalApplicationBootstrap {
    val lastRealApplication: android.app.Application? get() = null
    fun isExternalApplication(spec: ContainerLaunchSpec): Boolean = false
}
"""
    elif name in ("TargetApplicationFactory.kt", "ApplicationBootstrapResolver.kt", "TargetCrashGuard.kt"):
        text = "// Not included in this build.\n"
    elif name == "ContainerContextCalls.kt":
        text = cut(text, "        // The real location service", "        // Android only knows packages",
                   "        Context.LOCATION_SERVICE -> virtualLocationManager()\n")
    elif name == "ContainerContext.kt":
        text = edit(text, "hostContext = base.applicationContext,", "hostContext = checkNotNull(HostIdentity.application),")
        # No native file redirection. Expose only the directories actually created for this instance.
        text = cut(text, "    internal val visibleDataRoot: File", "    internal fun superGetSystemService(",
                   "    internal val visibleDataRoot: File get() = activeDataRoot\n\n")
        text = edit(text, '''        return File(
            File(externalStorageDir(), "Android/obb"),
            targetPackage
        )''', "        return actual")
        text = edit(text, '''        return arrayOf(
            File(File(externalStorageDir(), "Android/media"), targetPackage)
        )''', "        return arrayOf(actual)")
    elif name == "ContainerResourceBindings.kt":
        text = edit(text, '''        return File(
            File(externalStorageDir(), "Android/data/$targetPackage"),
            suffix
        )''', "        return actual")
    elif name == "ContainerSystemServices.kt":
        text = cut(text, "            val targetView =", "            args?.forEach")
    elif name == "MiniContainerEngine.kt":
        text = cut(text, "            RuntimeProxyPlugins.resolve(", "            appLauncher.launch(")
        text = cut(text, "    private fun launchHostFallback(", "    override suspend fun createInstance(")
    elif name == "SystemServiceIdentity.kt":
        text = edit(text, "features.browser.webUrlFromViewIntent", "container.api.webUrlFromViewIntent")
    elif name == "LaunchLoadingView.kt":
        text = cut(text, "    private val avatarBitmap:", "    private val backgroundPaint",
                   "    private val avatarBitmap: Bitmap? = null\n")
    elif name == "Models.kt":
        text = text[:text.index("data class AgentMessage(")]
    if name in ("Models.kt", "InstalledAppProjector.kt", "AppShortcutLoader.kt"):
        text = text.replace("import androidx.compose.ui.graphics.asImageBitmap\n", "")
        text = text.replace("import androidx.core.graphics.drawable.toBitmap\n", "")
        text = text.replace("import androidx.compose.ui.graphics.ImageBitmap", "import android.graphics.Bitmap as ImageBitmap")
        text = text.replace("bitmap.asImageBitmap()", "bitmap")
        if name == "InstalledAppProjector.kt":
            text = cut(text, "    private fun loadIcon(", "    private fun dataDirFor(",
                       "    private fun loadIcon(app: StoredApp): ImageBitmap? = null\n")
    text = text.replace("com.coke.nestspace.permission.CONTAINER_BROADCAST",
                        "com.clonebox.nestlab.permission.CONTAINER_BROADCAST")
    return text.replace("import com.coke.nestspace.container.session.TargetApplicationPublisher\n", "")

def stage(src, dest):
    generated.add(dest)
    original = src.read_text(encoding="utf-8")
    patched = adapt(src, original)
    if patched != original:
        patched = "// Modified for the CloneBox isolated engine lab. See tests/engine-lab/prepare.py.\n" + patched
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_text(patched, encoding="utf-8")

exclude = {"ContainerLocationManager.kt", "ContainerSelfCheck.kt", "ContainerLaunchProxyActivity.kt"}
for sub in ("container", "core/files", "core/reflection"):
    for src in (SRC / sub).rglob("*"):
        if src.suffix in {".java", ".kt"} and src.name not in exclude:
            stage(src, OUT / "java" / NS / src.relative_to(SRC))
stage(SRC / "data/Models.kt", OUT / "java" / NS / "data/Models.kt")
copy(MAIN / "java/android/content/IContentProvider.java", OUT / "java/android/content/IContentProvider.java")
api = REPO / "plugin-api/src/main/java" / NS
for src in api.rglob("*.java"):
    if src.stem.startswith("Runtime") or src.stem in {"PluginCapability", "PluginMetadata", "PluginMetadataRegistry", "PluginDescriptor"}:
        copy(src, OUT / "java" / NS / src.relative_to(api))
for src in (MAIN / "aidl").rglob("*.aidl"):
    copy(src, OUT / src.relative_to(MAIN))
copy(MAIN / "res/values/themes.xml", OUT / "res/values/themes.xml")
copy(REPO / "LICENSE", OUT / "assets/NestSpace-LICENSE")
copy(ROOT / "app/build/device-lab/staged/location-probe.apk", OUT / "assets/location-probe.apk")

android = "http://schemas.android.com/apk/res/android"
ET.register_namespace("android", android)
key = lambda name: "{" + android + "}" + name
root = ET.Element("manifest")
for name in ("INTERNET", "ACCESS_NETWORK_STATE"):
    ET.SubElement(root, "uses-permission", {key("name"): "android.permission." + name})
queries = ET.SubElement(root, "queries")
ET.SubElement(queries, "package", {key("name"): "com.kyepartner.express"})
app = ET.SubElement(root, "application", {
    key("name"): ".CloneLabApplication", key("allowBackup"): "false",
    key("label"): "分身空间 · 引擎对照", key("theme"): "@style/Theme.Virtual"
})
ET.SubElement(app, "activity", {key("name"): ".CloneLabActivity", key("exported"): "true",
              key("permission"): "android.permission.DUMP"})
for child in ET.parse(MAIN / "AndroidManifest.xml").getroot().find("application"):
    n = child.get(key("name"), "")
    if not n.startswith((".container.StageA", ".container.remote.Container", ".container.ContainerUiService")):
        continue
    if child.get(key("exported")) != "false":
        raise ValueError("Unexpected public container component " + n)
    affinity = child.get(key("taskAffinity"))
    if affinity:
        child.set(key("taskAffinity"), affinity.replace("com.coke.nestspace", "com.clonebox.nestlab"))
    app.append(child)
ET.indent(root)
manifest = OUT / "AndroidManifest.xml"
ET.ElementTree(root).write(manifest, encoding="utf-8", xml_declaration=True)
generated.add(manifest)
unexpected = {p for p in OUT.rglob("*") if p.is_file()} - generated
if unexpected:
    raise RuntimeError(f"Unexpected files in {OUT}. Review these before rebuilding: {unexpected}")
