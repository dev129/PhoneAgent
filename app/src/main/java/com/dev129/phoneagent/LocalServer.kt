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
        val cmd = launcher + listOf(binary.absolutePath) + args(cfg, port, keyFile)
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
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            if (!p.isAlive) {
                proc = null
                reader.join(2_000) // let the last lines of its output arrive before reporting
                throw IOException("The on-device engine stopped while loading (exit ${p.exitValue()}).\n" + lastLog(6))
            }
            if (cancelled()) { stop(); throw IOException("cancelled") }
            if (health(base) == 200) break
            if (System.currentTimeMillis() > deadline) { stop(); throw IOException("The model took too long to load.\n" + lastLog(6)) }
            Thread.sleep(500)
        }
        val e = Endpoint(base, key)
        endpoint = e
        running = cfg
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
        fun args(cfg: Config, port: Int, keyFile: File): List<String> = listOf(
            "-m", cfg.modelPath,
            "--host", "127.0.0.1", "--port", port.toString(),
            "--api-key-file", keyFile.absolutePath,
            "--jinja",                       // model's own chat template, with tool calling
            "-c", cfg.contextTokens.toString(),
            "-t", cfg.threads.toString(),
            "-np", "1",                      // one conversation at a time
            "--no-webui",
            "--no-warmup",
        )

        fun health(base: String): Int = try {
            val c = URL("$base/health").openConnection() as HttpURLConnection
            c.connectTimeout = 1000; c.readTimeout = 2000
            try { c.responseCode } finally { c.disconnect() }
        } catch (e: IOException) { -1 }

        private fun freePort(): Int = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }

        private fun randomKey(): String {
            val b = ByteArray(24); SecureRandom().nextBytes(b)
            return b.joinToString("") { "%02x".format(it) }
        }
    }
}
