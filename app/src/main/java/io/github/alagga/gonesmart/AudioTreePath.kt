package io.github.alagga.gonesmart

/** Maps an existing GMMP path to an Android ExternalStorageProvider document.
 * No folder enumeration, fuzzy filename matches or cross-volume fallback. */
internal object AudioTreePath {
    private fun validPath(value: String) = value.split('/').all {
        it.isNotEmpty() && it != "." && it != ".." && '\u0000' !in it
    }

    fun documentId(treeId: String, path: String): String? {
        val volume = treeId.substringBefore(':')
        val root = treeId.substringAfter(':', "")
        if (volume.isEmpty() || '/' in volume || !validPath(root)) return null
        val relative = when {
            volume.equals("primary", true) -> when {
                path.startsWith("/storage/emulated/0/") -> path.removePrefix("/storage/emulated/0/")
                path.startsWith("/sdcard/") -> path.removePrefix("/sdcard/")
                else -> return null
            }
            else -> {
                if (!path.startsWith("/storage/")) return null
                val rest = path.removePrefix("/storage/")
                if (!rest.substringBefore('/').equals(volume, true)) return null
                rest.substringAfter('/', "")
            }
        }
        if (!relative.startsWith("$root/") || !validPath(relative)) return null
        return "$volume:$relative"
    }
}
