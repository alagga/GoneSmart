package io.github.alagga.gonesmart

internal object AudioScanPolicy {
    fun priorityAllowed(auto: Boolean, preview: Boolean, inLibrary: Boolean, indexed: Boolean) =
        auto && !preview && inLibrary && !indexed

    fun refreshDue(size: Int, previous: Int, ageMs: Long): Boolean =
        size > 0 && (ageMs < 0 || ageMs >= if (size == previous) 86_400_000L else 30_000L)

    // PowerManager status values, not temperatures. On older Android versions the caller uses 0.
    private const val SEVERE = 3
    private const val CRITICAL = 4

    // Existing installations can retain a progress summary with double spaces.
    private val separator = Regex(" +• +")
    fun displayProgress(saved: String) = saved.replace(separator, " • ")

    fun stale(known: Set<String>, current: Set<String>, mounted: Set<String>): List<String> {
        if (current.isEmpty()) return emptyList()
        return known.filter { path ->
            if (path in current) return@filter false
            val volume = when {
                path.startsWith("/sdcard/") || path.startsWith("/storage/emulated/0/") -> "primary"
                path.startsWith("/storage/") -> path.removePrefix("/storage/").substringBefore('/')
                else -> return@filter false
            }
            mounted.any { it.equals(volume, true) }
        }
    }

    fun fingerprint(clips: List<FloatArray>): ByteArray {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        for (clip in clips) {
            val buffer = java.nio.ByteBuffer.allocate(4 + clip.size * 4)
            buffer.putInt(clip.size)
            buffer.asFloatBuffer().put(clip)
            digest.update(buffer.array())
        }
        return digest.digest()
    }

    fun threadCount(thermal: Int) = if (thermal >= SEVERE) 1 else 2

    fun restMs(thermal: Int, activeMs: Long): Long =
        if (thermal == SEVERE) activeMs.coerceIn(100L, 2000L) else 0L

    fun pauseReason(thermal: Int): String? = when {
        thermal >= CRITICAL -> "Cooling down (level $thermal)"
        else -> null
    }
}
