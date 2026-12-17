package com.coke.nestspace.container.location

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.IInterface
import android.os.Looper
import android.os.SystemClock
import com.coke.nestspace.container.ContainerContext
import com.coke.nestspace.container.HiddenApiCompat
import com.coke.nestspace.core.reflection.ReflectionDefaults
import com.coke.nestspace.integrations.location.CloneLocation
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/** Local test-only service. No reference to a host or system location service. */
internal object ContainerLocationManager {
    private val providers = listOf("gps", "network", "fused", "passive")

    fun create(context: ContainerContext): LocationManager? {
        if (Build.VERSION.SDK_INT < 31) return null
        return runCatching {
            HiddenApiCompat.ensure()
            val iface = Class.forName("android.location.ILocationManager")
            val local = Proxy.newProxyInstance(iface.classLoader, arrayOf(iface), Service(context))
            val constructor = LocationManager::class.java.getDeclaredConstructor(Context::class.java, iface)
            constructor.isAccessible = true
            constructor.newInstance(context, local)
        }.getOrNull()
    }

    private class Service(context: ContainerContext) : InvocationHandler {
        private val host = checkNotNull(com.coke.nestspace.container.identity.HostIdentity.application)
        private val pkg = context.targetPackage
        private val instance = context.instanceId
        private val handler = Handler(Looper.getMainLooper())
        // Android can share one transport between multiple providers. Confine
        // changes to the main looper and replace only the requested provider.
        private val tasks = mutableMapOf<Pair<IBinder, String>, Runnable>()

        private fun configured() = CloneLocation.load(host, pkg, instance) != null

        private fun fix(provider: String?): Location? {
            if (provider == null || provider !in providers) return null
            val point = CloneLocation.load(host, pkg, instance) ?: return null
            return Location(provider).apply {
                latitude = point.lat
                longitude = point.lon
                accuracy = 5f
                time = System.currentTimeMillis()
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                setMock(true)
            }.takeIf { it.isMock }
        }

        override fun invoke(proxy: Any, method: Method, args: Array<Any?>?): Any? {
            val provider = args?.firstOrNull() as? String
            return when (val name = method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "CloneLocationService"
                "getAllProviders", "getProviders" -> if (configured()) providers.toList() else emptyList<String>()
                "getBestProvider" -> if (configured()) "gps" else null
                "isLocationEnabled", "isLocationEnabledForUser" -> configured()
                "hasProvider", "isProviderEnabled", "isProviderEnabledForUser" ->
                    provider != null && provider in providers && configured()
                "getLastLocation", "getLastKnownLocation" -> fix(provider)
                "getCurrentLocation" -> {
                    val callback = transport(method, args, "android.location.ILocationCallback")
                    handler.post { deliver(callback, fix(provider), single = true) }
                    null
                }
                "registerLocationListener" -> {
                    if (provider != null && provider in providers && configured()) {
                        val listener = transport(method, args, "android.location.ILocationListener")
                        val request = args?.firstOrNull { it is LocationRequest } as? LocationRequest
                        handler.post { register(listener, provider, request) }
                    }
                    ReflectionDefaults.primitive(method.returnType)
                }
                "unregisterLocationListener" -> {
                    val binder = transport(method, args, "android.location.ILocationListener").asBinder()
                    handler.post {
                        tasks.keys.filter { it.first == binder }.forEach { key ->
                            tasks.remove(key)?.let { handler.removeCallbacks(it) }
                        }
                    }
                    ReflectionDefaults.primitive(method.returnType)
                }
                "registerLocationPendingIntent" ->
                    throw UnsupportedOperationException("Background location is unavailable in this lab")
                else -> {
                    if (name.startsWith("set") || name.contains("TestProvider") ||
                        name == "injectLocation" || name == "sendExtraCommand") {
                        throw SecurityException("Clone location is read-only")
                    }
                    ReflectionDefaults.collection(method.returnType)
                }
            }
        }

        private fun transport(method: Method, args: Array<Any?>?, type: String): IInterface {
            val index = method.parameterTypes.indexOfFirst { it.name == type }
            return args?.getOrNull(index) as? IInterface
                ?: throw UnsupportedOperationException("Unsupported location callback")
        }

        private fun register(listener: IInterface, provider: String, request: LocationRequest?) {
            val key = listener.asBinder() to provider
            val start = SystemClock.elapsedRealtime()
            val duration = request?.durationMillis ?: Long.MAX_VALUE
            val interval = (request?.intervalMillis ?: 1000L).coerceAtLeast(1000L)
            val task = object : Runnable {
                var remaining = request?.maxUpdates ?: Int.MAX_VALUE
                override fun run() {
                    if (tasks[key] !== this) return
                    val elapsed = SystemClock.elapsedRealtime() - start
                    if (elapsed < duration && key.first.isBinderAlive &&
                        deliver(listener, fix(provider), single = false) && --remaining > 0 &&
                        interval < duration - elapsed) {
                        handler.postDelayed(this, interval)
                    } else {
                        tasks.remove(key)
                    }
                }
            }
            tasks.put(key, task)?.let { handler.removeCallbacks(it) }
            handler.post(task)
        }

        private fun deliver(target: IInterface, point: Location?, single: Boolean): Boolean {
            if (!single && point == null) return false
            return runCatching {
                val type = if (single) "android.location.ILocationCallback" else "android.location.ILocationListener"
                val callback = Class.forName(type).methods.first {
                    if (single) it.name == "onLocation" && it.parameterCount == 1
                    else it.name == "onLocationChanged" && it.parameterCount == 2
                }
                callback.isAccessible = true
                if (single) callback.invoke(target, point)
                else callback.invoke(target, listOf(point), null)
            }.isSuccess
        }
    }
}
