package com.dev129.phoneagent

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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

    /**
     * Tells the screens that something changed, at most about 4 times a second. The listeners
     * read the newest state when they run, so the last change is never lost.
     */
    private fun changed() {
        if (!notifyQueued.compareAndSet(false, true)) return
        val wait = maxOf(0L, MIN_UI_GAP_MS - (SystemClock.uptimeMillis() - lastNotify))
        main.postDelayed({
            notifyQueued.set(false)
            lastNotify = SystemClock.uptimeMillis()
            listeners.forEach { l ->
                try { l.onModelState() } catch (e: Throwable) { app.crashLog.caught("model screen update", e) }
            }
        }, wait)
    }
    private val notifyQueued = AtomicBoolean(false)
    @Volatile private var lastNotify = 0L

    /** The repos to try for the chosen model, or null with [line] set to why not. */
    private fun reposFor(id: String): List<String>? =
        if (id == LocalModels.CUSTOM_ID) {
            val r = app.settings.localCustomRepo.trim()
            if (LocalModels.isValidRepo(r)) listOf(r) else { failWith("Type the custom model as owner/name, for example Qwen/Qwen3-4B-GGUF."); null }
        } else LocalModels.byId(id)?.repos ?: LocalModels.byId(LocalModels.DEFAULT_ID)!!.repos

    /** The file you said yes to, waiting for [DownloadService] to fetch it. */
    @Volatile private var pending: LocalModels.FileChoice? = null

    /**
     * Step 1 (here): find the file on Hugging Face and ask you. Step 2 ([DownloadService]):
     * fetch it in the background. Nothing slow runs on the screen thread.
     */
    fun start(confirm: Confirm) {
        if (downloading) return
        try {
            val s = app.settings
            if (!app.localEngine.supported) { failWith("This phone can't run the on-phone model (it needs a 64-bit ARM phone)."); return }
            val repos = reposFor(s.localModelId) ?: return
            if (!s.localAllowMobileData && !downloader.onUnmeteredNetwork()) {
                failWith("Connect to Wi-Fi first, or turn on \"Download on mobile data\" in Settings."); return
            }
            downloading = true; cancelled = false; failed = false; fraction = -1f; line = "Finding the model file…"; changed()
        } catch (e: Throwable) {
            app.crashLog.caught("starting the model download", e)
            failWith("Couldn't start the download: ${e.message ?: e.javaClass.simpleName}"); return
        }
        Thread({
            try {
                val f = downloader.resolve(reposFor(app.settings.localModelId) ?: throw IOException(line))
                if (cancelled) throw IOException(CANCELLED)
                downloader.checkSpace(f)
                if (!askOnce(confirm, f)) throw IOException(NOT_STARTED)
                if (cancelled) throw IOException(CANCELLED)
                pending = f
                line = "Starting the download…"; changed()
                main.post {
                    if (!DownloadService.start(app)) downloadWithoutService()
                }
            } catch (e: Throwable) {
                endWith(e)
            }
        }, "PhoneAgent-resolve").start()
    }

    /** Shows the dialog and waits for exactly one answer. No answer in 10 minutes counts as no. */
    private fun askOnce(confirm: Confirm, f: LocalModels.FileChoice): Boolean {
        val latch = CountDownLatch(1)
        val answered = AtomicBoolean(false)
        var yes = false
        main.post {
            try {
                confirm.ask(f) { ok -> if (answered.compareAndSet(false, true)) { yes = ok; latch.countDown() } }
            } catch (e: Throwable) {
                app.crashLog.caught("download dialog", e)
                if (answered.compareAndSet(false, true)) latch.countDown()
            }
        }
        latch.await(10, TimeUnit.MINUTES)
        return yes
    }

    /** Android didn't allow the background service; download in a plain thread instead. */
    fun downloadWithoutService() {
        if (pending == null) return
        Thread({ runPendingDownload { _, _ -> } }, "PhoneAgent-download").start()
    }

    /** Runs the download you said yes to. Called on a background thread by [DownloadService]. */
    fun runPendingDownload(progress: (String, Float) -> Unit) {
        val f = pending ?: run { if (downloading) endWith(IOException(NOT_STARTED)); return }
        pending = null
        try {
            val file = downloader.download(f, object : ModelDownloader.Listener {
                override fun onStatus(text: String) { fraction = -1f; line = text; changed(); progress(text, -1f) }
                override fun onProgress(done: Long, total: Long) {
                    if (cancelled) downloader.cancel()
                    fraction = done.toFloat() / maxOf(total, 1L)
                    line = "${LocalModels.gb(done)} of ${LocalModels.gb(total)} · ${(fraction * 100).toInt()}%"
                    changed(); progress(line, fraction)
                }
            })
            app.settings.localModelPath = file.absolutePath
            line = "Model ready: ${file.name} (${LocalModels.gb(file.length())})"
            fraction = 1f
            downloading = false
            changed()
        } catch (e: Throwable) {
            endWith(e)
        }
    }

    /** Ends the download with a plain message instead of crashing. */
    private fun endWith(e: Throwable) {
        if (e !is IOException) app.crashLog.caught("model download", e)
        failed = !cancelled && e.message != NOT_STARTED
        line = when {
            cancelled -> "Download cancelled. Tap Download to resume where it stopped."
            e.message == NOT_STARTED -> ""
            e is OutOfMemoryError -> "The phone ran out of memory during the download. Close other apps and tap Download again; it resumes."
            e is IOException -> e.message ?: "The download stopped. Tap Download again to resume."
            else -> "Something went wrong (${e.javaClass.simpleName}: ${e.message}). Tap Download again to resume. A log is in Settings > About > Share crash log."
        }
        downloading = false
        changed()
    }

    fun cancel() {
        cancelled = true
        downloader.cancel()
        if (downloading) { line = "Stopping…"; changed() }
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

    companion object {
        const val MIN_UI_GAP_MS = 250L
        private const val CANCELLED = "Download cancelled."
        private const val NOT_STARTED = "Download not started."
    }
}
