package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagWriteObservationTest {
    interface Tag {
        fun getArtist(): String
        fun setArtist(value: String)
        fun save(): Boolean
    }
    class Worker {
        fun doWork(): Any = Any()
        fun field(tag: Tag, key: String, value: String) = Unit
        fun file(path: String) = Unit
    }
    class AmbiguousWorker {
        fun doWork(): Any = Any()
        fun field(tag: Tag, key: String, value: String) = Unit
        fun file(path: String) = Unit
        fun another(path: String) = Unit
    }
    @Test fun resolvesUniqueShape() {
        val resolved = TagWriteObservation.resolve(Worker::class.java)!!
        assertEquals("field", resolved.field.name)
        assertEquals("file", resolved.file.name)
        assertEquals(Tag::class.java, resolved.tagType)
        assertNull(TagWriteObservation.resolve(AmbiguousWorker::class.java))
    }
    @Test fun summaryDoesNotExposeArbitraryKeysOrValues() {
        val s = TagWriteObservation.Session()
        s.file()
        s.field("artist", null)
        s.field("private text", null)
        s.saved(true)
        s.saved(false)
        val summary = s.summary()
        assertTrue(summary.contains("files=1 | saveTrue=1 | saveOther=1"))
        assertTrue(summary.contains("fields=artist | unknownFieldCalls=1"))
        assertFalse(summary.contains("private text"))
    }
}
