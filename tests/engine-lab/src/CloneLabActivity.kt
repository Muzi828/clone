package com.coke.nestspace

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.os.Bundle
import android.util.Log
import com.coke.nestspace.container.engine.ContainerEngine
import com.coke.nestspace.container.engine.EngineResult
import com.coke.nestspace.container.engine.MiniContainerEngine
import com.coke.nestspace.data.VirtualApp
import com.coke.nestspace.integrations.location.CloneLocation
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Explicit shell-only test entry. The platform enforces DUMP at Activity dispatch. */
class CloneLabActivity : Activity() {
    private companion object {
        const val TAG = "CloneBoxTest"
        const val LAB = "com.clonebox.nestlab"
        const val TARGET = "com.kyepartner.express"
        const val PROBE = "com.clonebox.probe"
        const val SPACE = "virtual-1"
        val runs = Mutex()
        var sharedEngine: ContainerEngine? = null
    }

    private val scope = MainScope()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scope.launch {
            try {
                val entry = ComponentName(this@CloneLabActivity, CloneLabActivity::class.java)
                check(BuildConfig.APPLICATION_ID == LAB && packageName == LAB)
                check(intent.component == entry && componentName == entry)
                check(packageManager.getActivityInfo(entry, 0).permission == Manifest.permission.DUMP)
                val test = requireNotNull(intent.getStringExtra("test"))
                require(test == "target" || test == "A" || test == "B")
                withContext(Dispatchers.IO) {
                    runs.withLock { runTest(test) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "engine result=failed exception=${e.javaClass.simpleName}")
            } finally {
                finish()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runTest(test: String) {
        Log.i(TAG, "engine test=$test stage=import")
        val context = applicationContext
        File(context.noBackupFilesDir, "lab-stages").writeText("test=$test\n")
        val engine = sharedEngine ?: MiniContainerEngine(context).also { sharedEngine = it }
        val app = if (test == "target") {
            val info = packageManager.getApplicationInfo(TARGET, 0)
            val paths = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty().toList()
            engine.install(SPACE, paths).checked().also { check(it.packageName == TARGET) }
        } else {
            installProbe(engine)
        }
        check(app.spaceId == SPACE)

        // NestSpace's implicit default is the most recently launched instance.
        // Use the persisted creation order instead so B -> A also stays isolated.
        Log.i(TAG, "engine test=$test stage=instance")
        val first = app.instances.first().id
        val instanceId = if (test == "target") first else {
            val second = app.instances.getOrNull(1)?.id
                ?: engine.createInstance(SPACE, app.packageName).checked().id
            check(first != second)
            if (test == "B") second else first
        }

        Log.i(TAG, "engine test=$test stage=location")
        if (test == "B") {
            CloneLocation.save(context, app.packageName, instanceId, 39.9042, 116.4074)
        } else {
            CloneLocation.save(context, app.packageName, instanceId, 31.2304, 121.4737)
        }

        Log.i(TAG, "engine test=$test stage=launch")
        // The lab engine excludes the host fallback branch before dispatch.
        val result = engine.launch(SPACE, app.packageName, instanceId).checked()
        check(!result.hostFallback && result.slot != null && result.spaceId == SPACE)
        check(result.packageName == app.packageName && result.instanceId == instanceId)
        Log.i(TAG, "engine test=$test result=dispatched")
    }

    private suspend fun installProbe(engine: ContainerEngine): VirtualApp {
        val apk = File.createTempFile("location-probe-", ".apk", cacheDir)
        try {
            assets.open("location-probe.apk").use { input ->
                apk.outputStream().use { output -> input.copyTo(output) }
            }
            val name = requireNotNull(packageManager.getPackageArchiveInfo(apk.path, 0)?.packageName)
            require(name == PROBE || name.startsWith("$PROBE."))
            return engine.install(SPACE, listOf(apk.path)).checked().also {
                check(it.packageName == name)
            }
        } finally {
            apk.delete()
        }
    }

    private fun <T> EngineResult<T>.checked(): T = when (this) {
        is EngineResult.Ok -> value
        is EngineResult.Error -> {
            val reason = code.takeIf { it.matches(Regex("[A-Z0-9_]{1,64}")) } ?: "UNKNOWN"
            Log.e(TAG, "engine result=error code=$reason")
            throw IllegalStateException()
        }
    }
}
