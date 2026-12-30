package io.github.alagga.gonesmart

/** GMMP's genre rows are shared across songs. Keep SQLite NOCASE spelling
 * in native requests, independently of the exact TCON spelling in the file. */
internal object TagGenreIndex {
    // SQLite's built-in NOCASE only folds ASCII.
    private fun key(value:String)=value.map { if(it in 'A'..'Z') it.lowercaseChar() else it }.joinToString("")

    fun resolve(value:String,lookup:(String)->List<String>):String {
        if(value.isEmpty()) return value
        val parts=value.split(';').map(String::trim)
        require(parts.size<=128 && parts.none { it.isEmpty() || '\u0000' in it }) { "Invalid genre list" }
        require(parts.distinctBy(::key).size==parts.size) { "Duplicate GMMP genre. Review before writing." }
        val quoted=parts.joinToString(",") { "'"+it.replace("'","''")+"'" }
        val rows=lookup("SELECT genre FROM genres WHERE genre COLLATE NOCASE IN ($quoted) LIMIT 129")
        val existing=rows.groupBy(::key)
        val resolved=parts.map { part ->
            val matches=existing[key(part)] ?: return@map part
            check(matches.size==1) { "Ambiguous shared GMMP genre. Review before writing." }
            matches.single()
        }
        return if(resolved==parts) value else resolved.joinToString("; ")
    }

    fun recoveryProblem(fileMatches:Boolean,peersMatch:Boolean):String?=when {
        !fileMatches -> "Original MP3 verification failed. Check Undo history."
        !peersMatch -> "MP3 and track index restored. Other album entries differ. Change remains interrupted."
        else -> null
    }
}
