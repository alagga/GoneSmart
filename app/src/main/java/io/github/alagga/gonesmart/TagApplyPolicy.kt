package io.github.alagga.gonesmart

/** Evidence-bound requests for test batches and single-song library operations. No path or unselected proposal is write authority. */
internal object TagApplyPolicy {
    // Only companion presentation data. A hit never authorizes a write.
    class PreviewCache<K:Any,V:Any> {
        private val entries=linkedMapOf<K,Pair<Long,V>>()
        fun remember(key:K,value:V,now:Long) {
            entries.remove(key)
            entries[key]=now to value
            if(entries.size>32) entries.remove(entries.keys.first())
        }
        fun lookup(key:K,now:Long):V? {
            val (time,value)=entries[key] ?: return null
            if(now-time in 0L..300_000L) return value
            entries.remove(key)
            return null
        }
        fun forget(key:K) { entries.remove(key) }
    }
    const val PREVIEW_BATCH = 10
    const val MAX_TRACKS = 2
    const val MAX_PAYLOAD = 100_000
    val indexedFields = listOf("Title","Artist","Album","Album artist","Composer","Genre","Year")
    val fields = indexedFields + "Remixer"
    private val metadataFields = fields - "Genre"
    private val genreFields = listOf("Genre")
    fun checkerFields(genre:Boolean) = if(genre) genreFields else metadataFields
    data class Edit(val id: Long, val filename: String, val digest: String,
                    val indexed: List<String>, val replacements: Map<String,String>)

    /** Bind scan evidence to the exact indexed path without exposing a path in review exports. */
    fun proof(path:String,bytes:ByteArray):String = TagTestTransaction.hash(
        (path+"\u0000"+TagTestTransaction.hash(bytes)).toByteArray(Charsets.UTF_8))

    fun manualField(track:TagAuditTrack,field:String):TagReviewPolicy.Item {
        require(field in fields)
        val current=if(field=="Remixer") track.rawRemixer.orEmpty() else baseline(track)[indexedFields.indexOf(field)]
        return TagReviewPolicy.Item(TagReviewPolicy.Key(track.key,field),
            TagAuditFinding(field,current,null,"Enter a value to create a draft.",TagAuditConfidence.REVIEW),
            TagReviewPolicy.Category.OPTIONAL,manualOnly=true)
    }

    private fun artists(text:String)=text.split(';').map(String::trim).filter(String::isNotEmpty)
    // Only the native relation may choose a different capitalization.
    // The projected MP3 must contain every requested credit with exact spelling.
    fun nativeCase(expected:String,raw:String,actual:String):Boolean {
        val wanted=artists(expected)
        if(wanted.isEmpty() || wanted!=artists(raw) || actual.length>4096) return false
        val names=wanted.map { it.lowercase() }
        return names.distinct().size==names.size && names.sorted()==artists(actual).map { it.lowercase() }.sorted()
    }
    fun sameArtistNames(expected:String,actual:String):Boolean {
        val wanted=artists(expected).map { it.lowercase() }.toSet()
        return wanted.isNotEmpty() && wanted==artists(actual).map { it.lowercase() }.toSet()
    }
    fun artistDifference(expected:String,actual:String):String {
        val wanted=artists(expected)
        val found=artists(actual)
        val a=wanted.map { it.lowercase() }
        val b=found.map { it.lowercase() }
        val kind=when {
            wanted.sorted()==found.sorted() -> "same"
            a.sorted()==b.sorted() -> "case"
            a.toSet()==b.toSet() -> "duplicates"
            found.isEmpty() -> "empty"
            else -> "different"
        }
        return "$kind expected=${wanted.size} actual=${found.size}"
    }

    // Only the Artist relation may differ from an otherwise known snapshot.
    fun artistOnly(current:List<String>,expected:List<String>):Boolean {
        if(current.size!=indexedFields.size || expected.size!=current.size) return false
        val artist=indexedFields.indexOf("Artist")
        return current[artist]!=expected[artist] && current.indices.all { i ->
            i==artist || current[i]==expected[i] ||
                (indexedFields[i] in setOf("Album artist","Composer","Genre") &&
                    artists(current[i]).sorted()==artists(expected[i]).sorted())
        }
    }

    fun unsupportedFormat(track:TagAuditTrack)=!track.filename.endsWith(".mp3",true)

    fun readOnlyReason(track:TagAuditTrack):String? = when {
        unsupportedFormat(track) -> "Automatically ignored · Only MP3 files can be edited"
        track.testWriteProof.isNullOrBlank() -> "Read-only · Scan again to verify this file"
        else -> null
    }

    fun baseline(track: TagAuditTrack) = listOf(track.title,track.artist,track.album,track.albumArtist,
        track.composer,track.genre,track.year.toString())

    // Only the confirmed keys can survive. An album and its artist are one
    // native operation, so a failed preflight excludes the pair.
    fun allowedFields(selected:Set<String>,blocked:Set<String>):Set<String> {
        require(selected.isNotEmpty() && fields.containsAll(selected) && selected.containsAll(blocked))
        val album=setOf("Album","Album artist")
        val excluded=if(blocked.any { it in album }) blocked+album else blocked
        return selected-excluded
    }

    // Some indexed names contain legacy C1 bytes. Never normalize a path or introduce
    // these characters into new credits. Keep line separators and ASCII controls out.
    fun unsafePathChar(c:Char)=c.code<32 || c.code==127 || c.code==133
    fun restorableYear(value:String)=value.length in 1..4 && value.all { it in '0'..'9' }
    fun validText(field:String,value:String,indexed:List<String>):Boolean {
        if(value.length>4096 || value.any(::unsafePathChar)) return false
        if(value.none(Char::isISOControl)) return true
        if(field!="Artist") return false
        val source=indexed[1].split(';').map(String::trim).toMutableList()
        return value.split(';').filter { it.any(Char::isISOControl) }.all { source.remove(it.trim()) }
    }

    fun checked(edits: List<Edit>,restore:Boolean=false): List<Edit> {
        require(edits.size in 1..MAX_TRACKS && edits.map { it.id }.distinct().size==edits.size) { "Select one or two distinct test copies" }
        edits.forEach { edit ->
            require(edit.id>0 && edit.filename.endsWith(".mp3",true) && edit.filename.length in 5..512 &&
                '/' !in edit.filename && '\\' !in edit.filename && edit.filename.none(::unsafePathChar)) { "Invalid MP3 file name" }
            require(edit.digest.matches(Regex("[a-f0-9]{64}")) && edit.indexed.size==indexedFields.size &&
                edit.indexed.all { it.length<=4096 && '\u0000' !in it })
            require(edit.replacements.isNotEmpty() && edit.replacements.keys.all { it in fields })
            edit.replacements.forEach { (field,value) ->
                require(validText(field,value,edit.indexed)) { "Invalid $field text or length" }
                if(value.isEmpty()) require(field in setOf("Album","Genre","Remixer") || restore && field!="Year")
                else require(if(restore && field=="Year") restorableYear(value) else TagReviewPolicy.manualValue(field,value)==value) { "Invalid $field value" }
                if(field=="Remixer" && value.isNotEmpty()) require(value.split(';').let { parts ->
                    parts.size<=16 && parts.all { it.trim().isNotEmpty() && it.trim().length<=512 } })
                val index=indexedFields.indexOf(field)
                if(index>=0 && !restore) require(value!=edit.indexed[index]) { "An unchanged value was selected" }
            }
        }
        return edits
    }
}
