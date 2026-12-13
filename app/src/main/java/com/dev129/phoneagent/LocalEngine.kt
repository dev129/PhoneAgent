package com.dev129.phoneagent

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Android side of the on-device model: finds the engine binary that ships inside the APK
 * (lib/arm64-v8a/libllamaserver.so, built from llama.cpp), starts it when a task needs it and
 * stops it after a few idle minutes so it doesn't hold RAM or warm the phone.
 */
class LocalEngine(private val ctx: Context, private val settings: Settings) {

    private val binary = File(ctx.applicationInfo.nativeLibraryDir, "libllamaserver.so")
    private val server = LocalServer(binary, File(ctx.filesDir, "engine"))
    private val timer = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var idleStop: ScheduledFuture<*>? = null

    val supported: Boolean get() = binary.exists() && Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a")

    val totalRamGb: Double get() {
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        return mi.totalMem / 1_073_741_824.0
    }

    val availRamGb: Double get() {
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        return mi.availMem / 1_073_741_824.0
    }

    fun endpoint(cancelled: () -> Boolean = { false }): LocalServer.Endpoint {
        idleStop?.cancel(false)
        if (!supported) throw java.io.IOException("The on-device model needs a 64-bit ARM phone.")
        val path = settings.localModelPath ?: throw java.io.IOException("Download a model first: Settings > On this phone.")
        val model = LocalModels.byId(settings.localModelId)
        val cfg = LocalServer.Config(
            modelPath = path,
            contextTokens = LocalModels.contextFor(model, totalRamGb),
            threads = LocalModels.threadsFor(Runtime.getRuntime().availableProcessors()),
        )
        return server.ensure(cfg, cancelled = cancelled)
    }

    /** Called when a task ends: keep the model loaded a little while for the next task. */
    fun scheduleIdleStop(minutes: Long = 3) {
        idleStop?.cancel(false)
        idleStop = timer.schedule({ try { server.stop() } catch (_: Throwable) {} }, minutes, TimeUnit.MINUTES)
    }

    fun stopNow() { idleStop?.cancel(false); server.stop() }

    fun lastLog(): String = server.lastLog()
}
