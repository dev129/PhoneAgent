package com.dev129.phoneagent

import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/**
 * Downloads the AI model once and keeps the state, so the setup card on the main screen and
 * the Settings screen always show the same progress, even after the screen rotates or reopens.
 */
class ModelSetup(private val app: PhoneAgentApp) {

    interface Listener { fun onModelState() }

    /** Asks you before a big download. Call [answer] with true to go ahead. */
    fun interface Confirm { fun ask(file: LocalModels.FileChoice, answer: (Boolean) -> Unit) }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    val downloader = ModelDownloader(app)

    @Volatile var downloading = false; private set
    /** 0..1 while the size is known, -1 while finding or checking the file. */
    @Volatile var fraction = -1f; private set
    @Volatile var line: String = ""; private set
    @Volatile var failed = false; private set
    @Volatile private var cancelled = false

    val ready: Boolean get() = app.settings.modelReady
    val readyFile: File? get() = app.settings.localModelPath?.let { File(it) }

    fun addListener(l: Listener) = listeners.add(l)
    fun removeListener(l: Listener) = listeners.remove(l)
    private fun changed() = main.post { listeners.forEach { it.onModelState() } }

    /** The repos to try for the chosen model, or null with [line] set to why not. */
    private fun reposFor(id: String): List<String>? =
        if (id == LocalModels.CUSTOM_ID) {
            val r = app.settings.localCustomRepo.trim()
            if (LocalModels.isValidRepo(r)) listOf(r) else { failWith("Type the custom model as owner/name, for example Qwen/Qwen3-4B-GGUF."); null }
        } else LocalModels.byId(id)?.repos ?: LocalModels.byId(LocalModels.DEFAULT_ID)!!.repos

    fun start(confirm: Confirm) {
        if (downloading) return
        val s = app.settings
        if (!app.localEngine.supported) { failWith("This phone can't run the on-phone model (it needs a 64-bit ARM phone)."); return }
        val repos = reposFor(s.localModelId) ?: return
        if (!s.localAllowMobileData && !downloader.onUnmeteredNetwork()) {
            failWith("Connect to Wi-Fi first, or turn on \"Download on mobile data\" in Settings."); return
        }
        downloading = true; cancelled = false; failed = false; fraction = -1f; line = "Finding the model file…"; changed()
        Thread {
            try {
                val f = downloader.resolve(repos)
                if (cancelled) throw IOException("Download cancelled.")
                val latch = CountDownLatch(1)
                var yes = false
                main.post { confirm.ask(f) { ok -> yes = ok; latch.countDown() } }
                latch.await()
                if (!yes || cancelled) throw IOException("Download not started.")
                val file = downloader.download(f, object : ModelDownloader.Listener {
                    override fun onStatus(text: String) { fraction = -1f; line = text; changed() }
                    override fun onProgress(done: Long, total: Long) {
                        if (cancelled) downloader.cancel()
                        fraction = done.toFloat() / maxOf(total, 1L)
                        line = "${LocalModels.gb(done)} of ${LocalModels.gb(total)} · ${(fraction * 100).toInt()}%"
                        changed()
                    }
                })
                s.localModelPath = file.absolutePath
                line = "Model ready: ${file.name} (${LocalModels.gb(file.length())})"
                fraction = 1f
            } catch (e: Exception) {
                failed = !cancelled && e.message != "Download not started."
                line = if (cancelled) "Download cancelled. Tap Download to resume where it stopped."
                       else e.message ?: e.javaClass.simpleName
            } finally {
                downloading = false
                changed()
            }
        }.start()
    }

    fun cancel() {
        cancelled = true
        downloader.cancel()
        line = "Stopping…"; changed()
    }

    fun delete() {
        if (downloading) return
        app.localEngine.stopNow()
        app.settings.localModelPath?.let { File(it).delete() }
        downloader.modelsDir.listFiles()?.forEach { it.delete() }
        app.settings.localModelPath = null
        failed = false; fraction = -1f; line = "Model deleted."
        changed()
    }

    private fun failWith(msg: String) { failed = true; line = msg; changed() }
}
