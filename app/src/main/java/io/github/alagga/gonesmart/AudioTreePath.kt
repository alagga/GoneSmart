package io.github.alagga.gonesmart

/** Maps an existing GMMP path to an Android ExternalStorageProvider document.
 * No folder enumeration, fuzzy filename matches or cross-volume fallback. */
internal object AudioTreePath {
    private fun validPath(value: String) = value.split('/').all {
        it.isNotEmpty() && it != "." && it != ".." && '\u0000' !in it
    }

    fun suggest(path: String): String? {
        val (volume, relative) = when {
            path.startsWith("/storage/emulated/0/") -> "primary" to path.removePrefix("/storage/emulated/0/")
            path.startsWith("/sdcard/") -> "primary" to path.removePrefix("/sdcard/")
            path.startsWith("/storage/") -> path.removePrefix("/storage/").let {
                it.substringBefore('/') to it.substringAfter('/', "")
            }
            else -> return null
        }
        if (!validPath(relative) || !validPath(volume) || ':' in volume || volume == "emulated") return null
        val parts = relative.split('/')
        val depth = if (parts.first().equals("Download", true)) 2 else 1
        if (parts.size <= depth || parts.first().equals("Android", true)) return null
        return volume + ":" + parts.take(depth).joinToString("/")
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
