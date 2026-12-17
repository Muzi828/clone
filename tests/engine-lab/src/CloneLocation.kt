package com.coke.nestspace.integrations.location

import android.content.Context
import android.system.Os
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** One fixed test point per instance. The launcher and guest run in separate processes. */
object CloneLocation {
    internal data class Point(val lat: Double, val lon: Double)

    private fun file(context: Context, packageName: String, instanceId: String): File {
        require(packageName.isNotBlank() && instanceId.isNotBlank() && '\u0000' !in packageName)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("${packageName}\u0000${instanceId}".toByteArray())
        val key = android.util.Base64.encodeToString(digest, android.util.Base64.URL_SAFE or
            android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
        return File(context.noBackupFilesDir, "clone-location-${key}")
    }

    fun save(context: Context, packageName: String, instanceId: String, lat: Double, lon: Double) {
        require(lat in -90.0..90.0 && lon in -180.0..180.0)
        val dest = file(context, packageName, instanceId)
        val tmp = File.createTempFile("location-", ".tmp", dest.parentFile)
        try {
            tmp.outputStream().use { stream ->
                val output = DataOutputStream(stream)
                output.writeDouble(lat)
                output.writeDouble(lon)
                output.flush()
                stream.fd.sync()
            }
            // Atomic replacement keeps concurrent readers from seeing a partial pair.
            Os.rename(tmp.path, dest.path)
        } finally {
            tmp.delete()
        }
    }

    internal fun load(context: Context, packageName: String, instanceId: String): Point? {
        if (packageName.isBlank() || instanceId.isBlank()) return null
        return try {
            DataInputStream(file(context, packageName, instanceId).inputStream()).use { input ->
                val point = Point(input.readDouble(), input.readDouble())
                point.takeIf { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 && input.read() == -1 }
            }
        } catch (_: IOException) {
            null
        }
    }
}
