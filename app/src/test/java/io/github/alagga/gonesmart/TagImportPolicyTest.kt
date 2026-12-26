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

    @Test fun plausibleGenreDoesNotCreateInboxWorkOrBlockMetadata() {
        val clean=TagScanCheck.genreRow(t.copy(genre="Glacial Wave; House"))
        assertTrue(TagImportPolicy.actionable(clean).isEmpty())
        assertEquals(mapOf("Artist" to "Artist; Guest"),TagImportPolicy.automatic(clean.copy(findings=listOf(safe))))
        val compound=TagScanCheck.genreRow(t.copy(genre="Glacial Wave/Cloudstep"),setOf("glacial wave","cloudstep"))
        assertEquals(TagReviewPolicy.Category.REVIEW,TagImportPolicy.actionable(compound).single().category)
        assertTrue(TagImportPolicy.automatic(compound,true).isEmpty())
        val duplicate=TagScanCheck.genreRow(t.copy(genre="Glacial Wave; Glacial Wave"))
        assertEquals(mapOf("Genre" to "Glacial Wave"),TagImportPolicy.automatic(duplicate))
    }

    @Test fun genreNormalizationRequiresExactLocalEvidence() {
        val duplicate=TagScanCheck.genreRow(t.copy(genre="House; House"))
        assertEquals(mapOf("Genre" to "House"),TagImportPolicy.automatic(duplicate))
        assertFalse(TagImportPolicy.safeGenre("House; House","Pop"))
        val mixed=TagScanCheck.genreRow(t.copy(genre="www.example.com;House"))
        assertEquals(mapOf("Genre" to "House"),TagImportPolicy.automatic(mixed,true))
        for(value in listOf("", "Unknown private style")) {
            val uncertain=TagScanCheck.genreRow(t.copy(genre=value))
            assertEquals(TagReviewPolicy.Category.MISSING,TagImportPolicy.actionable(uncertain).single().category)
            assertTrue(TagImportPolicy.automatic(uncertain.copy(findings=uncertain.findings+safe),true).isEmpty())
            assertEquals(mapOf("Artist" to "Artist; Guest"),TagImportPolicy.automatic(uncertain.copy(findings=listOf(safe))))
        }
    }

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

    @Test fun clearOnlyVerifiedWholePromotionsAlongsideSafeChanges() {
        val track=t.copy(album="Free Download",genre="https://example.com/promo")
        val album=TagAuditFinding("Album",track.album,"","Promo",TagAuditConfidence.REVIEW,remove=true)
        val genre=checkNotNull(TagAuditGenrePolicy.inspect(track))
        val r=Row(track,listOf(album,genre,safe),null)
        assertTrue(TagImportPolicy.automatic(r).isEmpty())
        assertEquals(mapOf("Album" to "","Genre" to "","Artist" to "Artist; Guest"),TagImportPolicy.automatic(r,true))
        assertTrue(TagImportPolicy.automatic(r.copy(findings=r.findings+review),true).isEmpty())
        assertTrue(TagImportPolicy.automatic(r.copy(track=track.copy(album="Real album")),true).isEmpty())
        assertFalse(TagImportPolicy.removable("Genre","www.example.com;House"))
        assertFalse(TagImportPolicy.removable("Genre","Rock"))
        assertFalse(TagImportPolicy.removable("Album","My Free Download Tour"))
        assertFalse(TagImportPolicy.removable("Title","Free Download"))
        assertFalse(TagImportPolicy.removable("Remixer","Free Download"))
        val empty=TagImportPolicy.empty()
        val pending=TagImportPolicy.merge(empty,empty.copy(rows=listOf(r)),emptySet())
        assertEquals(1,pending.rows.size)
        val rest=r.verified(mapOf("Album" to "","Artist" to "Artist; Guest"))
        assertEquals("Genre",TagImportPolicy.actionable(rest).single().key.field)
        assertTrue(TagImportPolicy.merge(pending,empty.copy(rows=listOf(rest),
            ignored=setOf(TagReviewPolicy.Key(track.key,"Genre"))),setOf(track.key)).rows.isEmpty())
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
