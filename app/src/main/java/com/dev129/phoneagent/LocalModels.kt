package com.dev129.phoneagent

import org.json.JSONArray

/**
 * Small models that run on the phone (llama.cpp, GGUF format). Pure logic, testable off-device.
 *
 * The app never hard-codes a file name: on the phone it asks Hugging Face which .gguf files a repo
 * has (with their size and SHA-256), picks the preferred 4-bit file, shows you the size, downloads
 * it once and checks the SHA-256 before using it.
 */
object LocalModels {

    data class Model(
        val id: String,
        val label: String,
        /** Repos tried in order; the first is llama.cpp's or the model maker's official upload. */
        val repos: List<String>,
        val approxGb: Double,
        val minRamGb: Int,
        val contextTokens: Int,
    )

    val CATALOG = listOf(
        Model("qwen3-1.7b", "Qwen3 1.7B (default, fastest)", listOf("ggml-org/Qwen3-1.7B-GGUF", "Qwen/Qwen3-1.7B-GGUF"), 1.1, 6, 8192),
        Model("qwen3-4b", "Qwen3 4B (smarter, about 2x slower, needs 8 GB RAM)", listOf("Qwen/Qwen3-4B-GGUF", "ggml-org/Qwen3-4B-GGUF"), 2.5, 8, 8192),
    )
    const val DEFAULT_ID = "qwen3-1.7b"
    const val CUSTOM_ID = "custom"

    /** Quantisations in order of preference (4-bit first; Q8_0 only if nothing smaller exists). */
    val QUANT_ORDER = listOf("Q4_K_M", "Q4_K_S", "Q4_0", "IQ4_XS", "Q5_K_M", "Q5_0", "Q6_K", "Q8_0")

    fun byId(id: String?): Model? = CATALOG.firstOrNull { it.id == id }

    data class FileChoice(val repo: String, val path: String, val size: Long, val sha256: String?) {
        val url: String get() = "https://huggingface.co/$repo/resolve/main/" + path.split('/').joinToString("/") { encodeSeg(it) }
        val fileName: String get() = path.substringAfterLast('/')
    }

    fun treeUrl(repo: String) = "https://huggingface.co/api/models/$repo/tree/main"

    /** "owner/name" only, so a typed repo can't point the download anywhere else. */
    fun isValidRepo(repo: String) = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,95}/[A-Za-z0-9][A-Za-z0-9_.-]{0,95}").matches(repo)

    /**
     * Picks the best single-file GGUF from a Hugging Face tree listing.
     * Skips split files (-00001-of-00002), vision projectors (mmproj) and files over [maxBytes].
     */
    fun pickFile(repo: String, tree: JSONArray, maxBytes: Long = Long.MAX_VALUE): FileChoice? {
        data class C(val path: String, val size: Long, val sha: String?, val rank: Int)
        val cands = ArrayList<C>()
        for (i in 0 until tree.length()) {
            val f = tree.optJSONObject(i) ?: continue
            if (f.optString("type") != "file") continue
            val path = f.optString("path")
            val lower = path.lowercase()
            if (!lower.endsWith(".gguf") || lower.contains("mmproj") || Regex("-\\d{5}-of-\\d{5}").containsMatchIn(lower)) continue
            val lfs = f.optJSONObject("lfs")
            val size = lfs?.optLong("size", -1)?.takeIf { it > 0 } ?: f.optLong("size", -1)
            if (size <= 0 || size > maxBytes) continue
            val sha = lfs?.optString("oid")?.takeIf { Regex("[0-9a-f]{64}").matches(it) }
            val upper = path.uppercase()
            val rank = QUANT_ORDER.indexOfFirst { q -> Regex("[-_.]${Regex.escape(q)}[-.]").containsMatchIn(upper.replace(".GGUF", ".")) }
            if (rank < 0) continue
            cands += C(path, size, sha, rank)
        }
        val best = cands.minWithOrNull(compareBy<C>({ it.rank }, { it.size })) ?: return null
        return FileChoice(repo, best.path, best.size, best.sha)
    }

    /** Threads for llama.cpp: the big cores. Snapdragon 865 (S20 FE) has 4 big + 4 little. */
    fun threadsFor(cpuCount: Int): Int = when {
        cpuCount >= 8 -> 4
        cpuCount >= 4 -> cpuCount - 1
        else -> 1
    }

    /** Context we ask for, smaller on phones with less RAM. */
    fun contextFor(model: Model?, totalRamGb: Double): Int {
        val want = model?.contextTokens ?: 8192
        return if (totalRamGb < 7.0) minOf(want, 6144) else want
    }

    fun gb(bytes: Long): String = String.format(java.util.Locale.US, "%.2f GB", bytes / 1_000_000_000.0)

    private fun encodeSeg(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
