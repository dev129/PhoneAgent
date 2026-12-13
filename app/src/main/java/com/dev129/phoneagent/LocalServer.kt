package com.dev129.phoneagent

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.security.SecureRandom

/**
 * Runs llama.cpp's llama-server as a child process on 127.0.0.1 and waits until it is ready.
 * Pure JVM (no Android calls) so it can be tested off-device.
 *
 * - Listens on loopback only, on a free port, and requires a random key that only this app knows
 *   (written to a private file), so other apps on the phone can't use it.
 * - [launcher] is empty on the phone; the off-device test passes an emulator (qemu) here.
 */
class LocalServer(
    private val binary: File,
    private val workDir: File,
    private val launcher: List<String> = emptyList(),
) {
    data class Config(val modelPath: String, val contextTokens: Int, val threads: Int)
    data class Endpoint(val baseUrl: String, val apiKey: String)

    @Volatile private var proc: Process? = null
    @Volatile private var endpoint: Endpoint? = null
    @Volatile private var running: Config? = null
    /** True from a new engine start until [takeFreshStart] is called (used to restore the saved prompt cache once). */
    @Volatile private var fresh = false

    fun takeFreshStart(): Boolean { val f = fresh; fresh = false; return f }

    /** Where the engine may save and restore its prompt cache (llama.cpp --slot-save-path). */
    val slotDir: File get() = File(workDir, "slots")
    private val logTail = ArrayDeque<String>()

    val isRunning: Boolean get() = proc?.isAlive == true

    fun lastLog(lines: Int = 12): String = synchronized(logTail) { logTail.takeLast(lines).joinToString("\n") }

    /** Starts the server for [cfg] (or reuses it if already running with the same config). */
    @Synchronized
    fun ensure(cfg: Config, timeoutMs: Long = 180_000, cancelled: () -> Boolean = { false }): Endpoint {
        val ep = endpoint
        if (ep != null && isRunning && running == cfg) return ep
        stop()
        if (!binary.exists()) throw IOException("The on-device engine isn't in this build (needs a 64-bit ARM phone).")
        if (!File(cfg.modelPath).isFile) throw IOException("The model file is missing. Download it in Settings.")
        workDir.mkdirs()
        val key = randomKey()
        val keyFile = File(workDir, "server.key")
        keyFile.writeText(key)
        keyFile.setReadable(false, false); keyFile.setReadable(true, true)
        val port = freePort()
        slotDir.mkdirs()
        val cmd = launcher + listOf(binary.absolutePath) + args(cfg, port, keyFile, slotDir)
        val pb = ProcessBuilder(cmd).directory(workDir).redirectErrorStream(true)
        pb.environment()["HOME"] = workDir.absolutePath
        pb.environment()["TMPDIR"] = workDir.absolutePath
        pb.environment()["LLAMA_CACHE"] = File(workDir, "cache").absolutePath
        val p = pb.start()
        proc = p
        val reader = Thread({
            try {
                p.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(logTail) { logTail.addLast(line.take(400)); while (logTail.size > 200) logTail.removeFirst() }
                }
            } catch (_: IOException) {}
        }, "llama-server-log").apply { isDaemon = true; start() }

        val base = "http://127.0.0.1:$port"
        var listeningSince = 0L
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            if (!p.isAlive) {
                proc = null
                reader.join(2_000) // let the last lines of its output arrive before reporting
                throw IOException("The on-device engine stopped while loading (exit ${p.exitValue()}).\n" + lastLog(6))
            }
            if (cancelled()) { stop(); throw IOException("cancelled") }
            val h = check(base)
            if (h.code == 200) break
            if (h.blocked) {
                // Android refused the connection itself (e.g. its plain-http rule): waiting won't help.
                stop(); throw IOException("The app couldn't talk to its own engine: ${h.error}")
            }
            if (listeningSince == 0L && lastLog(40).contains("listening on")) listeningSince = System.currentTimeMillis()
            if (listeningSince > 0 && System.currentTimeMillis() - listeningSince > 20_000) {
                // The engine says it is up but the health check still fails: report why instead of waiting minutes.
                stop(); throw IOException("The engine started but the app can't reach it (${h.error ?: "status ${h.code}"}).\n" + lastLog(4))
            }
            if (System.currentTimeMillis() > deadline) { stop(); throw IOException("The model took too long to load.\n" + lastLog(6)) }
            Thread.sleep(500)
        }
        val e = Endpoint(base, key)
        endpoint = e
        running = cfg
        fresh = true
        return e
    }

    @Synchronized
    fun stop() {
        val p = proc ?: return
        proc = null; endpoint = null; running = null
        p.destroy()
        try { if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly() } catch (_: InterruptedException) { p.destroyForcibly() }
    }

    companion object {
        fun args(cfg: Config, port: Int, keyFile: File, slotDir: File? = null): List<String> = listOf(
            "-m", cfg.modelPath,
            "--host", "127.0.0.1", "--port", port.toString(),
            "--api-key-file", keyFile.absolutePath,
            "--jinja",                       // model's own chat template, with tool calling
            "-c", cfg.contextTokens.toString(),
            "-t", cfg.threads.toString(),
            "-np", "1",                      // one conversation at a time
            "--no-ui",                       // no built-in chat page
            "--no-warmup",
        ) + (if (slotDir != null) listOf("--slot-save-path", slotDir.absolutePath + "/") else emptyList())

        /**
         * Saves or restores the engine's prompt cache (slot 0) to/from [filename] in the slot dir.
         * Restoring the cached system prompt and tool list skips about 2000 tokens of reading on the
         * first step after the engine starts. Returns false on any failure; callers just carry on.
         */
        fun slotAction(ep: Endpoint, action: String, filename: String): Boolean = try {
            val c = URL("${ep.baseUrl}/slots/0?action=$action").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true
            c.connectTimeout = 2_000; c.readTimeout = 60_000
            c.setRequestProperty("content-type", "application/json")
            c.setRequestProperty("authorization", "Bearer ${ep.apiKey}")
            try {
                c.outputStream.use { it.write(org.json.JSONObject().put("filename", filename).toString().toByteArray()) }
                c.responseCode in 200..299
            } finally { c.disconnect() }
        } catch (e: Exception) { false }

        /** code is the HTTP status or -1; [blocked] means Android itself refused the request. */
        data class Health(val code: Int, val error: String? = null, val blocked: Boolean = false)

        fun check(base: String): Health = try {
            val c = URL("$base/health").openConnection() as HttpURLConnection
            c.connectTimeout = 1000; c.readTimeout = 2000
            try { Health(c.responseCode) } finally { c.disconnect() }
        } catch (e: java.net.UnknownServiceException) {
            Health(-1, e.message ?: "blocked by Android", blocked = true)
        } catch (e: SecurityException) {
            Health(-1, e.message ?: "blocked by Android", blocked = true)
        } catch (e: IOException) {
            Health(-1, "${e.javaClass.simpleName}: ${e.message}")
        }

        fun health(base: String): Int = check(base).code

        private fun freePort(): Int = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }

        private fun randomKey(): String {
            val b = ByteArray(24); SecureRandom().nextBytes(b)
            return b.joinToString("") { "%02x".format(it) }
        }
    }
}
