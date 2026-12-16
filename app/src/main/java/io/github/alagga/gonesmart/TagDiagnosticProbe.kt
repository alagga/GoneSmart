package io.github.alagga.gonesmart

import android.content.Context
import android.os.ParcelFileDescriptor
import java.io.File
import java.lang.reflect.Method

/** An explicit native test edit permits a second experiment on a PRIVATE temporary clone only. */
internal object TagDiagnosticProbe {
    data class Factory(val receiver: Any, val method: Method, val fileType: String, val flag: Boolean)
    private data class Field(val setter: String, val getter: String, val id: String, val value: Any)
    private val fields = listOf(
        Field("setTrackName", "getTrackName", "TIT2", "GS Test Title"),
        Field("setArtist", "getArtist", "TPE1", "GS Alpha; GS Beta"),
        Field("setAlbum", "getAlbum", "TALB", "GS Test Album"),
        Field("setAlbumArtist", "getAlbumArtist", "TPE2", "GS Album Artist"),
        Field("setComposer", "getComposer", "TCOM", "GS Composer"),
        Field("setGenre", "getGenre", "TCON", "House; Trance"),
        Field("setYear", "getYear", "YEAR", 2024)
    )

    fun run(context: Context, source: TagDiagnosticId3.Snapshot, factory: Factory?, tagType: Class<*>, log: (String) -> Unit) {
        val tmp = File.createTempFile("gonesmart-tag-probe-", ".mp3", context.cacheDir)
        try {
            fun update(original: TagDiagnosticId3.Snapshot, values: List<String>): TagDiagnosticId3.Snapshot {
                tmp.writeBytes(TagDiagnosticId3.setRemixer(original, values))
                val result = TagDiagnosticId3.read(tmp)
                val expected = values.takeIf { it.isNotEmpty() }?.joinToString(if (original.version == 3) "/" else "\u0000")
                check(result.text("TPE4") == expected && result.count("TPE4") == (if (expected == null) 0 else 1))
                check(original.version == result.version && original.unchangedTail(result) && original.changedFrames(result).all { it == "TPE4" })
                return result
            }
            val single = update(source, listOf("GS Remixer"))
            val multiple = update(single, listOf("GS Rémi", "GS 第二"))
            update(multiple, emptyList())
            log("raw TPE4 add/replace/unicode/multiple/remove=PASS | ID3v2.${source.version} | originalCount=${source.count("TPE4")} | all other frames and audio tail unchanged")
            // Re-seed TPE4 before invoking the independently identified native factory.
            val seeded = update(source, listOf("GS Remixer"))
            if (factory == null) { log("native isolated write=SKIP (factory not observed)"); return }
            val close = tagType.getMethod("close")
            val save = TagWriteObservation.save(tagType) ?: error("save shape")
            val valid = tagType.getMethod("isValid")
            val setters = fields.associateWith { f -> tagType.getMethod(f.setter, if (f.value is Int) Int::class.javaPrimitiveType!! else String::class.java) }
            val getters = fields.associateWith { f -> tagType.getMethod(f.getter) }
            fun <T> withTag(action: (Any) -> T): T = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_WRITE).use { fd ->
                val tag = factory.method.invoke(factory.receiver, fd.fd, factory.fileType, factory.flag) ?: error("null tag")
                check(tagType.isInstance(tag))
                try { check(valid.invoke(tag) == true); action(tag) } finally { close.invoke(tag) }
            }
            val saveResult = withTag { tag ->
                fields.forEach { f -> setters.getValue(f).invoke(tag, f.value) }
                save.invoke(tag) == true
            }
            val reopened = withTag { tag -> fields.associate { f -> f.id to (getters.getValue(f).invoke(tag) == f.value) } }
            val actual = TagDiagnosticId3.read(tmp)
            val raw = fields.associate { f ->
                val value = if (f.id == "YEAR") actual.text("TYER") ?: actual.text("TDRC") else actual.text(f.id)
                f.id to (value == f.value.toString())
            }
            val changes = seeded.changedFrames(actual)
            val expectedChanges = fields.map { it.id }.toSet() + setOf("TYER", "TDRC")
            log("native isolated write | save=$saveResult | reopen=$reopened | rawExact=$raw | version=${seeded.version}->${actual.version} | tailSame=${seeded.unchangedTail(actual)} | remixerPreserved=${actual.text("TPE4") == seeded.text("TPE4") && actual.count("TPE4") == 1} | otherChanged=${changes - expectedChanges}")
            // Only synthetic values can be printed; report how separators were represented without leaking originals.
            for (id in listOf("TPE1", "TCON")) {
                val value = actual.text(id)
                log("native multi-value $id | frameCount=${actual.count(id)} | semicolons=${value?.count { it == ';' }} | nulls=${value?.count { it == '\u0000' }} | slashes=${value?.count { it == '/' }}")
            }
            tmp.writeBytes(source.bytes)
            check(tmp.readBytes().contentEquals(source.bytes))
            log("isolated exact restore=PASS")
        } finally {
            if (!tmp.delete() && tmp.exists()) log("private temporary file cleanup failed")
        }
    }
}
