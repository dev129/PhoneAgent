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
        val cfg = currentConfig().copy(modelPath = path)
        val ep = server.ensure(cfg, cancelled = cancelled)
        if (server.takeFreshStart()) {
            // A new engine: load the saved system-prompt cache instead of reading it again (~2000 tokens).
            val name = prefixName(cfg)
            if (File(server.slotDir, name).isFile && !LocalServer.slotAction(ep, "restore", name)) File(server.slotDir, name).delete()
        }
        return ep
    }

    private val warming = java.util.concurrent.atomic.AtomicBoolean(false)
    private val prefillClient by lazy { LocalClient({ endpoint() }) }

    /**
     * Starts the engine and reads the system prompt in the background when you are about to type a
     * task, and saves that cache to disk once so later engine starts can skip it.
     */
    fun warmUp() {
        if (!supported || settings.localModelPath == null) return
        if (!warming.compareAndSet(false, true)) return
        Thread({
            try {
                idleStop?.cancel(false)
                val ep = endpoint()
                if (prefillClient.prefill(Tools.SYSTEM_PROMPT, Tools.definitions())) {
                    val cfg = currentConfig()
                    val name = prefixName(cfg)
                    if (!File(server.slotDir, name).isFile) {
                        server.slotDir.listFiles()?.forEach { if (it.name.startsWith("prefix-")) it.delete() }
                        LocalServer.slotAction(ep, "save", name)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                warming.set(false)
                try { if (!PhoneAgentApp.instance.agent.running) scheduleIdleStop() } catch (_: Throwable) {}
            }
        }, "engine-warmup").apply { isDaemon = true; start() }
    }

    private fun currentConfig(): LocalServer.Config {
        val model = LocalModels.byId(settings.localModelId)
        return LocalServer.Config(
            modelPath = settings.localModelPath ?: "",
            contextTokens = LocalModels.contextFor(model, totalRamGb),
            threads = LocalModels.threadsFor(Runtime.getRuntime().availableProcessors()),
        )
    }

    /** The saved cache is only valid for the same model, engine, context size, prompt and tools. */
    private fun prefixName(cfg: LocalServer.Config): String {
        val f = File(cfg.modelPath)
        val key = listOf(cfg.modelPath, f.length(), binary.length(), cfg.contextTokens, Tools.SYSTEM_PROMPT, Tools.definitions().toString())
            .joinToString("\u0000")
        val h = java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return "prefix-" + h.take(8).joinToString("") { "%02x".format(it) } + ".bin"
    }

    /** Called when a task ends: keep the model loaded a little while for the next task. */
    fun scheduleIdleStop(minutes: Long = 5) {
        idleStop?.cancel(false)
        idleStop = timer.schedule({ try { server.stop() } catch (_: Throwable) {} }, minutes, TimeUnit.MINUTES)
    }

    fun stopNow() { idleStop?.cancel(false); server.stop() }

    fun lastLog(): String = server.lastLog()
}
