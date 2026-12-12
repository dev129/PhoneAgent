package com.dev129.phoneagent

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Turning the accessibility service back on without opening Settings. Android only allows this
 * if you granted WRITE_SECURE_SETTINGS once over adb (optional, see SETUP.md). Without it the
 * "Turn back on" button opens the Accessibility settings page instead.
 */
object Reenable {

    fun canWriteSecureSettings(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun component(ctx: Context): String =
        ComponentName(ctx, AgentAccessibilityService::class.java).flattenToString()

    /** Pure: adds our component to the ':'-separated list, without touching other services. */
    fun withService(current: String?, ours: String): String {
        val parts = current.orEmpty().split(':').filter { it.isNotBlank() }
        return if (parts.any { it.equals(ours, ignoreCase = true) }) parts.joinToString(":")
        else (parts + ours).joinToString(":")
    }

    fun turnOn(ctx: Context): Boolean {
        if (!canWriteSecureSettings(ctx)) return false
        return try {
            val cr = ctx.contentResolver
            val now = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, withService(now, component(ctx)))
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        } catch (e: SecurityException) {
            false
        }
    }
}
