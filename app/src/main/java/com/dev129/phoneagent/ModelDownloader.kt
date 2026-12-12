package com.dev129.phoneagent

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * One-time model download from Hugging Face, over Wi-Fi by default.
 * Resumes a broken download, checks free space first and the SHA-256 at the end.
 */
class ModelDownloader(private val ctx: Context) {

    interface Listener {
        fun onStatus(text: String)
        fun onProgress(done: Long, total: Long)
    }

    @Volatile private var cancelled = false
    fun cancel() { cancelled = true }

    val modelsDir: File get() = File(ctx.filesDir, "models").apply { mkdirs() }

    /** True on Wi-Fi (or any unmetered network). Never throws: an unknown network counts as metered. */
    fun onUnmeteredNetwork(): Boolean = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    } catch (e: Exception) {
        PhoneAgentApp.instance.crashLog.caught("Wi-Fi check", e)
        false
    }

    /** Asks Hugging Face which file to fetch. Runs on a background thread. */
    fun resolve(repos: List<String>): LocalModels.FileChoice {
        var lastErr: Exception? = null
        for (repo in repos) {
            if (!LocalModels.isValidRepo(repo)) continue
            try {
                val text = get(LocalModels.treeUrl(repo))
                LocalModels.pickFile(repo, JSONArray(text))?.let { return it }
                lastErr = IOException("No single-file 4-bit or 8-bit GGUF in $repo.")
            } catch (e: Exception) { lastErr = e }
        }
        throw IOException("Couldn't find the model file: ${lastErr?.message}")
    }

    /** Throws a plain message if the phone doesn't have room for [f] (plus 300 MB to spare). */
    fun checkSpace(f: LocalModels.FileChoice) {
        val target = File(modelsDir, f.fileName)
        if (target.isFile && target.length() == f.size) return
        val part = File(modelsDir, f.fileName + ".part")
        val need = spaceNeeded(f.size, if (part.exists()) part.length() else 0L)
        val free = modelsDir.usableSpace
        if (free < need) throw IOException("Not enough storage: the model needs ${LocalModels.gb(need)} free and the phone has ${LocalModels.gb(free)}. Free up space and tap Download again.")
    }

    /** Downloads [f] into the models folder and returns the finished file. */
    fun download(f: LocalModels.FileChoice, listener: Listener): File {
        cancelled = false
        val target = File(modelsDir, f.fileName)
        if (target.isFile && target.length() == f.size) return target
        val part = File(modelsDir, f.fileName + ".part")
        checkSpace(f)

        var attempt = 0
        while (part.length() < f.size) {
            if (cancelled) throw IOException("Download cancelled. It will resume from ${LocalModels.gb(part.length())} next time.")
            attempt++
            try {
                fetchInto(f, part, listener)
            } catch (e: IOException) {
                if (cancelled || attempt >= 6) throw IOException("Download stopped: ${e.message}. Tap Download again to resume.")
                listener.onStatus("Connection dropped, retrying…")
                Thread.sleep(3000L * attempt)
            }
        }
        listener.onStatus("Checking the file…")
        if (part.length() != f.size) throw IOException("Size mismatch; delete the model and try again.")
        if (!isGguf(part)) { part.delete(); throw IOException("The file isn't a GGUF model; deleted it.") }
        f.sha256?.let { want ->
            val got = sha256(part) { done -> listener.onProgress(done, f.size) }
            if (!got.equals(want, ignoreCase = true)) { part.delete(); throw IOException("Checksum didn't match, so I deleted the file. Try again.") }
        }
        if (!part.renameTo(target)) throw IOException("Couldn't save the model file.")
        return target
    }

    private fun fetchInto(f: LocalModels.FileChoice, part: File, listener: Listener) {
        val have = if (part.exists()) part.length() else 0L
        val conn = (URL(f.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000; readTimeout = 60_000
            instanceFollowRedirects = true
            if (have > 0) setRequestProperty("Range", "bytes=$have-")
        }
        try {
            val code = conn.responseCode
            if (code != 200 && code != 206) throw IOException("HTTP $code")
            val append = code == 206 && have > 0
            RandomAccessFile(part, "rw").use { raf ->
                if (!append) raf.setLength(0)
                raf.seek(if (append) have else 0)
                var done = if (append) have else 0L
                val buf = ByteArray(1 shl 16)
                var lastReport = 0L
                conn.inputStream.use { input ->
                    while (true) {
                        if (cancelled) throw IOException("cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        raf.write(buf, 0, n)
                        done += n
                        if (done - lastReport > 4_000_000) { listener.onProgress(done, f.size); lastReport = done }
                    }
                }
                listener.onProgress(done, f.size)
            }
        } finally { conn.disconnect() }
    }

    private fun get(url: String): String {
        val c = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 30_000 }
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode} from Hugging Face")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    companion object {
        /** Bytes still to fetch plus 300 MB, so the phone isn't left completely full. */
        fun spaceNeeded(size: Long, have: Long): Long = maxOf(0L, size - have) + 300_000_000L

        fun isGguf(f: File): Boolean = try {
            f.inputStream().use { val b = ByteArray(4); it.read(b) == 4 && String(b, Charsets.US_ASCII) == "GGUF" }
        } catch (e: IOException) { false }

        fun sha256(f: File, progress: (Long) -> Unit = {}): String {
            val md = MessageDigest.getInstance("SHA-256")
            var done = 0L
            f.inputStream().use { input ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    md.update(buf, 0, n); done += n
                    if (done % (64L shl 20) < (1 shl 20)) progress(done)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
