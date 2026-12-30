package io.github.alagga.gonesmart

import java.io.*
import java.util.zip.*
import org.json.*
import org.junit.Assert.*
import org.junit.Test

class TagLibraryAiTest {
    private val t=TagAuditTrack("9","file.mp3","Title","Artist","Album","Genre",folder="/Music",year=2020,
        rawRemixer="Original",testWriteProof="a".repeat(64))
    private val row=TagReviewSession.Row(t,emptyList(),null,written=setOf("Artist"))
    private val session=TagReviewSession.Snapshot(listOf(row),listOf(row),setOf("Title"),TagReviewPolicy.Category.SAFE,
        0,0,emptySet(),emptySet(),emptyMap(),emptyMap(),emptyMap(),"")
    private fun change(field:String="Artist",value:String="New")=JSONObject()
        .put("id",TagLibraryAi.id(t)).put("field",field).put("value",value).put("reason","Evidence")
    private fun response(vararg values:JSONObject)=JSONObject().put("schema",TagLibraryAi.RESPONSE)
        .put("changes",JSONArray(values.toList())).toString().toByteArray()
    private fun archive(vararg parts:ByteArray)=ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            parts.forEachIndexed { i,b -> zip.putNextEntry(ZipEntry("$i.json")); zip.write(b); zip.closeEntry() }
        }
    }.toByteArray()
    @Test fun genreExchangeLimitsContextAndAcceptsOnlyGenreDrafts() {
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use { TagLibraryAi.export(listOf(row),it,true) {} }
        ZipInputStream(out.toByteArray().inputStream()).use {
            assertNotNull(it.nextEntry)
            val root=JSONObject(String(it.readBytes()))
            assertEquals("gonesmart.genre.request.v1",root.getString("schema"))
            assertFalse(root.getJSONArray("tracks").getJSONObject(0).getJSONObject("tags").has("Remixer"))
        }
        val payload=response(change(),change("Genre","House"))
        assertTrue(runCatching { TagLibraryAi.read(payload.inputStream(),session,true) }.isFailure)
        val json=JSONObject(String(payload)).put("schema",TagLibraryAi.GENRE_RESPONSE)
        val result=TagLibraryAi.read(json.toString().byteInputStream(),session,true)
        assertEquals(1,result.skipped)
        assertEquals("Genre",result.snapshot.ai.keys.single().field)
        assertTrue(result.snapshot.selected.isEmpty())
        assertFalse(TagAuditGenrePolicy.validAiValue("House; www.example.com"))
    }

    @Test fun exportAllBeyondFindingsLimitWithoutPaths() {
        val out=ByteArrayOutputStream()
        val rows=List(2001) { row.copy(track=t.copy(key=(it+1).toString())) }
        ZipOutputStream(out).use { zip -> TagLibraryAi.export(rows,zip) {} }
        val ids=hashSetOf<String>()
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while(zip.nextEntry!=null) {
                val json=String(zip.readBytes())
                assertFalse(json.contains("Music"))
                assertFalse(json.contains(t.testWriteProof!!))
                val tracks=JSONObject(json).getJSONArray("tracks")
                assertTrue(tracks.length() in 1..100)
                for(i in 0 until tracks.length()) {
                    val track=tracks.getJSONObject(i)
                    assertTrue(ids.add(track.getString("id")))
                    assertEquals(7,track.getJSONObject("tags").length())
                    assertFalse(track.getJSONObject("tags").has("Genre"))
                    assertEquals("Original",track.getJSONObject("tags").getString("Remixer"))
                }
            }
        }
        assertEquals(2001,ids.size)
    }
    @Test fun solvedAndPreviouslyCleanFieldsReturnAsUnselectedDrafts() {
        val result=TagLibraryAi.read(archive(response(change()),response(change("Genre","Pop"),change("Remixer","Mix"))).inputStream(),session)
        val s=result.snapshot
        assertEquals(2,result.accepted)
        assertEquals(1,result.skipped)
        assertFalse(s.ai.keys.any { it.field=="Genre" })
        assertTrue(s.selected.isEmpty())
        assertEquals(2,s.ai.size)
        assertEquals(row.items.map { it.key }.toSet()+s.ai.keys,s.rows.single().items.map { it.key }.toSet())
        assertEquals(s.ai.keys,s.rows.single().items.filter { it.manualOnly }.map { it.key }.toSet())
        assertEquals(row.written,s.rows.single().written)
        val file=File.createTempFile("session",".bin")
        try {
            TagReviewSession.save(file,s)
            val loaded=TagReviewSession.load(file)
            assertEquals(s.ai,loaded.ai)
            assertEquals(s.rows.single().items,loaded.rows.single().items)
        } finally { file.delete() }
    }
    @Test fun rejectDuplicatesWithoutPartialImportAndSkipStaleOrLocked() {
        val one=response(change())
        assertTrue(runCatching { TagLibraryAi.read(archive(one,one).inputStream(),session) }.isFailure)
        assertTrue(runCatching { TagLibraryAi.read("{}".byteInputStream(),session) }.isFailure)
        val key=TagReviewPolicy.Key(t.key,"Artist")
        val stale=row.copy(track=t.copy(genre="Other"))
        for(s in listOf(session.copy(rows=listOf(stale)),session.copy(manual=mapOf(key to "Draft")),
            session.copy(selected=setOf(key)),session.copy(ignored=setOf(key)))) {
            assertSame(s,TagLibraryAi.read(one.inputStream(),s).snapshot)
        }
        assertEquals(3,TagLibraryAi.read(response(change("Year","0"),change("Genre",""),change("Path")).inputStream(),session).skipped)
    }
}
