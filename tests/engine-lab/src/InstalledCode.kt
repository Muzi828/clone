package com.coke.nestspace.container

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import com.coke.nestspace.container.identity.HostIdentity
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/** Share only the package manager's immutable code. Data stays in the instance. */
internal object InstalledCode {
    // The system crash buffer may contain only the terminal signal. Record
    // local milestones separately, without any user files or coordinates.
    fun stage(name: String) {
        val root = checkNotNull(HostIdentity.application).noBackupFilesDir
        File(root, "lab-stages").appendText("${android.os.Process.myPid()} $name\n")
        android.util.Log.i("CloneBoxTest", name)
    }

    // Let LoadedApk initialize declared framework dependencies and the APK's
    // AppComponentFactory exactly once. Do not bind or return the source app's data.
    fun context(thread: Any, info: ApplicationInfo, dataRoot: File): Context {
        check(info.dataDir == dataRoot.absolutePath && dataRoot.isDirectory)
        // LoadedApk also adds the native path for pure-Java packages, which
        // have no extracted libraries. Android requires a non-null directory.
        if (info.nativeLibraryDir.isNullOrEmpty()) {
            val lib = File(dataRoot, "lib")
            check(lib.isDirectory || lib.mkdirs())
            info.nativeLibraryDir = lib.absolutePath
        }
        for (field in listOf("credentialProtectedDataDir", "deviceProtectedDataDir")) {
            val dir = if (field == "deviceProtectedDataDir") File(dataRoot, "device_protected") else dataRoot
            check(dir.isDirectory || dir.mkdirs())
            ApplicationInfo::class.java.getField(field).set(info, dir.path)
        }
        val copy = ApplicationInfo(info)
        val compatibility = Class.forName("android.content.res.CompatibilityInfo")
        val defaultInfo = compatibility.getField("DEFAULT_COMPATIBILITY_INFO").get(null)
        val apk = thread.javaClass.getMethod("getPackageInfoNoCheck",
            ApplicationInfo::class.java, compatibility).invoke(thread, copy, defaultInfo)
        check(apk != null)
        val impl = Class.forName("android.app.ContextImpl")
        val factory = impl.getDeclaredMethod("createAppContext",
            Class.forName("android.app.ActivityThread"), Class.forName("android.app.LoadedApk"))
        factory.isAccessible = true
        val base = factory.invoke(null, thread, apk) as Context
        check(base.dataDir.canonicalFile == dataRoot.canonicalFile && base.packageName == info.packageName)
        Thread.currentThread().contextClassLoader = base.classLoader
        stage("private-context")
        return base
    }

    fun verifyStorage(context: Context, expected: File) {
        val root = expected.canonicalFile
        check(context.dataDir.canonicalFile == root)
        val dirs = listOf(context.filesDir, context.cacheDir, context.noBackupFilesDir, context.codeCacheDir)
        for (dir in dirs) {
            check(dir.canonicalFile.parentFile == root)
            val probe = File.createTempFile("lab-", ".tmp", dir)
            try {
                probe.writeText("instance")
                check(probe.readText() == "instance")
            } finally {
                check(probe.delete())
            }
        }
        stage("storage-verified")
    }

    /** Finish the binding that normally follows Instrumentation.newApplication. */
    fun attach(guest: ContainerContext, app: Application) {
        val base = guest.baseContext
        val impl = Class.forName("android.app.ContextImpl")
        check(impl.isInstance(base) && base.packageName == guest.targetPackage)
        check(base.dataDir.canonicalFile == guest.dataDir.canonicalFile)
        val apk = checkNotNull(impl.getDeclaredField("mPackageInfo").apply {
            isAccessible = true
        }.get(base))
        val owner = apk.javaClass.getDeclaredField("mApplication").apply { isAccessible = true }
        check(owner.get(apk) == null || owner.get(apk) === app)
        guest.bindPackageInfo(apk)
        guest.targetApplication = app
        impl.getDeclaredMethod("setOuterContext", Context::class.java).apply {
            isAccessible = true
        }.invoke(base, app)
        owner.set(apk, app)
        check(base.applicationContext === app && guest.applicationContext === app)
        stage("application-bound")
    }

    private fun digest(file: File): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { stream ->
            val buf = ByteArray(131072)
            while (true) {
                val size = stream.read(buf)
                if (size < 0) return hash.digest()
                hash.update(buf, 0, size)
            }
        }
    }

    fun matching(context: Context, pkg: String, imported: String): ApplicationInfo? {
        val pm = context.packageManager
        val installed = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return null
        val source = File(installed.sourceDir)
        val copy = File(imported)
        if (!installed.splitSourceDirs.isNullOrEmpty() || source.path != installed.publicSourceDir ||
            !source.path.startsWith("/data/app/") || !source.isFile || !source.canRead() ||
            source.canWrite() || source.length() == 0L || source.length() != copy.length()) return null
        if (!MessageDigest.isEqual(digest(copy), digest(source))) return null
        check(pm.getApplicationInfo(pkg, 0).sourceDir == source.path)
        return installed
    }
}
