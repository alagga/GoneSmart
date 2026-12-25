package io.github.alagga.gonesmart

import io.github.alagga.gonesmart.TagReviewSession.Row
import org.junit.Assert.*
import org.junit.Test

class TagImportPolicyTest {
    private val t=TagAuditTrack("7","song.mp3","Title","Artist","Album","House",
        testWriteProof="a".repeat(64),rawRemixer="")
    private val safe=TagAuditFinding("Artist","Artist","Artist; Guest","Explicit credit",TagAuditConfidence.CLEAR_TEXT)
    private val review=TagAuditFinding("Title","Title","Better title","Check",TagAuditConfidence.REVIEW)
    private val row=Row(t,listOf(safe),null)

    @Test fun onlyNewUniqueMp3PathsAndIds() {
        val known=t.copy(key="6",testWriteProof="old")
        val ids=setOf(known.key)
        val paths=setOf("old")
        val moved=known.copy(testWriteProof="moved")
        val reindexed=known.copy(key="5")
        val unsupported=t.copy(key="4",filename="song.m4a",testWriteProof="different")
        assertEquals(listOf(t),TagImportPolicy.fresh(listOf(t,moved,reindexed,unsupported),ids,paths))
        assertTrue(TagImportPolicy.fresh(listOf(t,t.copy(key="9")),ids,paths).isEmpty())
        assertTrue(TagImportPolicy.fresh(listOf(t),ids+t.key,paths).isEmpty())
    }

    @Test fun noWritesForConflictsUnknownRemixersOrDeletes() {
        assertEquals(mapOf("Artist" to "Artist; Guest"),TagImportPolicy.automatic(row))
        assertTrue(TagImportPolicy.automatic(row.copy(findings=listOf(safe,review))).isEmpty())
        assertTrue(TagImportPolicy.automatic(row.copy(track=t.copy(rawRemixer=null))).isEmpty())
        assertTrue(TagImportPolicy.automatic(row.copy(findings=listOf(safe.copy(field="Album",proposed="",remove=true)))).isEmpty())
        val remix=safe.copy(field="Remixer",before="",proposed="New")
        val raw=TagScanCheck.reconcile(row.copy(findings=listOf(safe,remix)),"Existing",false,emptySet())
        assertTrue(TagImportPolicy.automatic(raw).isEmpty())
        assertEquals(mapOf("Artist" to "Artist; Guest"),TagImportPolicy.automatic(
            TagScanCheck.reconcile(row.copy(findings=listOf(safe,remix)),"New",false,emptySet())))
    }

    @Test fun reviewCountsFilesAndPreservesConcurrentImportsAndDrafts() {
        val first=row.copy(findings=listOf(safe,review))
        val other=row.copy(track=t.copy(key="99"))
        val empty=TagImportPolicy.empty()
        val open=empty.copy(rows=listOf(first))
        val initial=TagImportPolicy.merge(empty,open,emptySet())
        assertEquals(1,initial.rows.size)
        val later=TagImportPolicy.merge(initial,empty.copy(rows=listOf(other)),emptySet())
        val key=TagReviewPolicy.Key("7","Title")
        val one=TagImportPolicy.merge(later,open.copy(ignored=setOf(key)),setOf("7"))
        assertEquals(2,one.rows.size)
        val draft=TagImportPolicy.merge(one,open.copy(manual=mapOf(key to "Draft")),setOf("7"))
        assertEquals("Draft",draft.manual[key])
        val done=TagImportPolicy.merge(draft,open.copy(ignored=first.items.map { it.key }.toSet()),setOf("7"))
        assertEquals(listOf(other),done.rows)
        assertTrue(done.manual.isEmpty())
    }
}
