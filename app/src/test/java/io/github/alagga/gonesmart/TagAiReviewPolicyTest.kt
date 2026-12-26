package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class TagAiReviewPolicyTest {
    private val track = TagAuditTrack("native-id", "artist - song.mp3", "song", "artist", "album", "")
    private val item = TagReviewPolicy.Item(TagReviewPolicy.Key(track.key, "Artist"),
        TagAuditFinding("Artist", "artist", "Artist", "reason", TagAuditConfidence.REVIEW),
        TagReviewPolicy.Category.REVIEW)
    private val case = TagAiReviewPolicy.Case(track, item)

    @Test fun bothCheckersExchangeMoreThanTwoThousandInOneDocument() {
        for(field in listOf("Artist","Genre")) {
            val cases=(1..4200).map { i ->
                val t=track.copy(key=i.toString(),album="x".repeat(2048))
                val f=item.copy(key=TagReviewPolicy.Key(t.key,field),
                    category=if(field=="Genre") TagReviewPolicy.Category.MISSING else TagReviewPolicy.Category.REVIEW,
                    finding=item.finding.copy(field=field,proposed=null))
                TagAiReviewPolicy.Case(t,f)
            }
            val file=java.io.File.createTempFile("ai-review",".json")
            try {
                file.bufferedWriter().use { TagAiReviewJson.write(cases,it) }
                assertTrue(file.length()>8L*1024*1024)
                file.bufferedReader().use { source ->
                    val json=com.google.gson.stream.JsonReader(source)
                    json.beginObject()
                    assertEquals("schema",json.nextName())
                    assertEquals(TagAiReviewPolicy.REQUEST_SCHEMA,json.nextString())
                    assertEquals("instructions",json.nextName())
                    json.skipValue()
                    assertEquals("cases",json.nextName())
                    json.beginArray()
                    cases.forEach { c ->
                        json.beginObject()
                        assertEquals("case",json.nextName())
                        assertEquals(c.id,json.nextString())
                        while(json.hasNext()) { json.nextName(); json.skipValue() }
                        json.endObject()
                    }
                    json.endArray()
                    json.endObject()
                }
                file.bufferedWriter().use { out ->
                    out.write("""{"decisions":[""")
                    cases.forEachIndexed { index,c ->
                        if(index>0) out.write(",")
                        out.write("""{"case":"${c.id}","action":"keep","value":null,"reason":"${"x".repeat(2000)}"}""")
                    }
                    out.write("""],"schema":"${TagAiReviewPolicy.RESPONSE_SCHEMA}"}""")
                }
                assertTrue(file.length()>8L*1024*1024)
                val result=file.inputStream().use { TagAiReviewJson.read(it,cases) }
                assertEquals(cases.size,result.drafts.size)
                assertEquals(0,result.rejected)
                assertTrue(result.drafts.all { it.solved && it.value==null })
            } finally { file.delete() }
        }
    }

    @Test fun malformedOrDuplicateResponseDoesNotReturnPartialDrafts() {
        val row="""{"case":"${case.id}","value":null,"action":"keep","reason":"ok"}"""
        fun doc(rows:String)="""{"schema":"${TagAiReviewPolicy.RESPONSE_SCHEMA}","decisions":[$rows]}"""
        for(bad in listOf(doc("$row,$row"),doc(row)+" garbage",doc(row).dropLast(1),
            doc(row.replace("null","123")),doc(row.replace("null","null,\"value\":null")),
            doc(row.replace("ok","x".repeat(70000))))) {
            assertTrue(runCatching { TagAiReviewJson.read(bad.byteInputStream(),listOf(case)) }.isFailure)
        }
    }

    @Test fun caseIdentityChangesWithScanEvidence() {
        assertEquals(case.id, TagAiReviewPolicy.Case(track.copy(), item.copy()).id)
        assertNotEquals(case.id, TagAiReviewPolicy.Case(track.copy(title = "Other version"), item).id)
        assertNotEquals(case.id, TagAiReviewPolicy.Case(track.copy(key = "different"), item).id)
        assertNotEquals(case.id, TagAiReviewPolicy.Case(track, item.copy(finding = item.finding.copy(proposed = "Other"))).id)
        assertEquals(64, case.id.length)
        assertFalse(case.id.contains("native-id"))
    }
    @Test fun acceptsOnlyValidReviewDraftsAndNotes() {
        val decisions = listOf(
            TagAiReviewPolicy.Decision(case.id, "replace", "Correct Artist", "Verified credits"),
            TagAiReviewPolicy.Decision("invented", "replace", "Unknown", "guess"))
        val result = TagAiReviewPolicy.resolve(listOf(case), decisions)
        assertEquals(1, result.rejected)
        assertEquals(item.key, result.drafts.single().key)
        assertEquals("Correct Artist", result.drafts.single().value)
        val keep = TagAiReviewPolicy.resolve(listOf(case),
            listOf(TagAiReviewPolicy.Decision(case.id, "keep", null, "Current is correct")))
        assertNull(keep.drafts.single().value)
        assertEquals(0, keep.rejected)
    }
    @Test fun solvedLeavesReviewAndUncertainCanBeRetried() {
        for (action in listOf("replace", "keep", "uncertain")) {
            val value = if (action == "replace") "New artist" else null
            val draft = TagAiReviewPolicy.resolve(listOf(case),
                listOf(TagAiReviewPolicy.Decision(case.id, action, value, "Evidence"))).drafts.single()
            assertEquals(action == "uncertain", TagAiReviewPolicy.eligible(item, draft))
            assertEquals(if (action == "uncertain") TagReviewPolicy.Category.REVIEW
                else TagReviewPolicy.Category.AI_SOLVED, draft.category)
            assertTrue(TagAiReviewPolicy.eligible(item, null))
        }
    }

    @Test fun genreFiltersStaySeparateWhileCompactExchangeIncludesBoth() {
        fun genre(t:TagAuditTrack,proposal:String?):TagAiReviewPolicy.Case {
            val finding=TagAuditFinding("Genre",t.genre,proposal,"Check genre",TagAuditConfidence.REVIEW)
            val field=TagReviewPolicy.items(t,listOf(finding),setOf("Genre")).single { it.key.field=="Genre" }
            return TagAiReviewPolicy.Case(t,field)
        }
        val missing=genre(track,null)
        val unknown=genre(track.copy(key="other",genre="Local style"),null)
        val suggestion=genre(track.copy(key="proposed",genre="old"),"House")
        assertEquals(TagReviewPolicy.Category.MISSING,missing.item.category)
        assertEquals(TagReviewPolicy.Category.MISSING,unknown.item.category)
        assertEquals(TagReviewPolicy.Category.REVIEW,suggestion.item.category)
        val cases=listOf(missing,unknown,suggestion)
        assertEquals(cases,TagAiReviewPolicy.exportCases(cases,emptySet()))
        assertEquals(listOf(missing,suggestion),TagAiReviewPolicy.exportCases(cases,
            setOf(missing.item.key,suggestion.item.key)))
        val old=TagAiReviewPolicy.Case(track,missing.item.copy(category=TagReviewPolicy.Category.REVIEW))
        assertEquals(old.id,missing.id)
        val drafts=TagAiReviewPolicy.resolve(cases,listOf(
            TagAiReviewPolicy.Decision(old.id,"replace","House","Evidence"),
            TagAiReviewPolicy.Decision(unknown.id,"uncertain",null,"No evidence"),
            TagAiReviewPolicy.Decision(suggestion.id,"keep",null,"Already correct"))).drafts.associateBy { it.key }
        assertEquals(TagReviewPolicy.Category.MISSING,drafts.getValue(unknown.item.key).category)
        assertTrue(TagAiReviewPolicy.eligible(unknown.item,drafts[unknown.item.key]))
        assertEquals("House",drafts.getValue(missing.item.key).value)
        assertFalse(TagAiReviewPolicy.eligible(missing.item,drafts[missing.item.key]))
        assertEquals(TagReviewPolicy.Category.AI_SOLVED,drafts.getValue(suggestion.item.key).category)
    }

    @Test fun selectionOnlyNarrowsNeedsReview() {
        val other = TagAiReviewPolicy.Case(track, item.copy(key = item.key.copy(field = "Title")))
        val missing = TagAiReviewPolicy.Case(track, item.copy(key = item.key.copy(field = "Album"),
            category = TagReviewPolicy.Category.MISSING))
        val cases = listOf(case, other, missing)
        assertEquals(listOf(case, other), TagAiReviewPolicy.exportCases(cases, setOf(missing.item.key)))
        assertEquals(listOf(other), TagAiReviewPolicy.exportCases(cases, setOf(other.item.key, missing.item.key)))
        assertTrue(TagAiReviewPolicy.exportCases(listOf(missing), emptySet()).isEmpty())
    }

    @Test fun rejectsDuplicateAndUnsafeResponses() {
        val decision = TagAiReviewPolicy.Decision(case.id, "replace", "A", "reason")
        assertThrows(IllegalArgumentException::class.java) {
            TagAiReviewPolicy.resolve(listOf(case), listOf(decision, decision))
        }
        for (invalid in listOf(decision.copy(value = ""), decision.copy(value = "artist"),
                decision.copy(value = "one\ntwo"), decision.copy(action = "delete"), decision.copy(reason = ""))) {
            assertEquals(1, TagAiReviewPolicy.resolve(listOf(case), listOf(invalid)).rejected)
        }
    }
}
