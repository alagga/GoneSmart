package io.github.alagga.gonesmart

import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Read-only evidence for the 4.2.1 native tag editor. Does not dispatch the
 * editor, invoke a writer, read private tag text, or authorize Apply.
 */
internal object TagWriteObservation {
    private val fields = setOf("trackname", "artist", "album", "albumArtist", "composer", "genre", "year",
        "albumArt", "comment", "trackNo", "discNo", "lyrics", "artistSort", "albumSort", "albumArtistSort", "composerSort")

    data class Boundary(val work: Method, val field: Method, val file: Method, val tagType: Class<*>)

    /** Only used for the APK-inspected version; ambiguous shapes fail closed. */
    fun resolve(worker: Class<*>): Boundary? {
        val work = worker.declaredMethods.singleOrNull {
            it.name == "doWork" && it.parameterCount == 0 && !Modifier.isStatic(it.modifiers) &&
                it.returnType != java.lang.Void.TYPE
        } ?: return null
        val field = worker.declaredMethods.singleOrNull {
            val p = it.parameterTypes
            p.size == 3 && p[0].isInterface && p[1] == String::class.java && p[2] == String::class.java &&
                it.returnType == java.lang.Void.TYPE && !Modifier.isStatic(it.modifiers) &&
                save(it.parameterTypes[0]) != null &&
                p[0].methods.any { m -> m.name == "getArtist" && m.parameterCount == 0 &&
                    m.returnType == String::class.java } &&
                p[0].methods.any { m -> m.name == "setArtist" && m.parameterTypes.contentEquals(arrayOf(String::class.java)) &&
                    m.returnType == java.lang.Void.TYPE }
        } ?: return null
        val file = worker.declaredMethods.singleOrNull {
            it.parameterTypes.contentEquals(arrayOf(String::class.java)) && it.returnType == java.lang.Void.TYPE &&
                !Modifier.isStatic(it.modifiers)
        } ?: return null
        return Boundary(work, field, file, field.parameterTypes[0])
    }

    fun save(type: Class<*>): Method? = type.methods.singleOrNull {
        it.name == "save" && it.parameterCount == 0 && !Modifier.isStatic(it.modifiers) &&
            it.returnType == java.lang.Boolean.TYPE
    }

    class Session {
        private val observedFields = sortedSetOf<String>()
        private val implementations = sortedSetOf<String>()
        var files = 0
            private set
        private var success = 0
        private var failure = 0
        private var unknownFields = 0
        fun file() { files++ }
        fun field(key: String?, implementation: Class<*>?) {
            if (key in fields) observedFields.add(key!!) else unknownFields++
            implementation?.let { implementations.add(it.name) }
        }
        fun saved(result: Any?) {
            if (result == true) success++ else failure++
        }
        fun summary(): String = "files=$files | saveTrue=$success | saveOther=$failure | fields=" +
            observedFields.joinToString(",") + " | unknownFieldCalls=$unknownFields | implementations=" +
            implementations.joinToString(",")
    }
}
