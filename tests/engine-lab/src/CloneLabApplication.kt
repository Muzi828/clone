package com.coke.nestspace

import android.app.Application
import com.coke.nestspace.container.ContainerProcessPool
import com.coke.nestspace.container.ContainerSessions
import com.coke.nestspace.container.api.RuntimeHostIdentity
import com.coke.nestspace.container.identity.HostIdentity

/** A dedicated process per instance. No desktop, agent, plugin loader, proxy or remote server. */
class CloneLabApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        check(packageName == "com.clonebox.nestlab")
        RuntimeHostIdentity.packageName = packageName
        HostIdentity.captureProcess(this)
        ContainerSessions.installHostActivityInstrumentation(this)
        if (getProcessName() == packageName) {
            ContainerProcessPool.retireStaleSlots(this)
            ContainerProcessPool.resetLaunchedFlagsAfterHostRestart(this)
        }
    }
}
