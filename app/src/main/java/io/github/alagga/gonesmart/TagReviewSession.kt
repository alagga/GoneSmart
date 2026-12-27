package io.github.alagga.gonesmart

import io.github.alagga.gonesmart.TagReviewPolicy.Key
import io.github.alagga.gonesmart.TagReviewPolicy.Category
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.*
import org.json.JSONObject

/** The local snapshot is private. External JSONL reports only supply decisions
 * for matching findings and never provide paths, write proofs or online queries. */
internal object TagReviewSession {
    data class Row(val track:TagAuditTrack,val findings:List<TagAuditFinding>,val query:TagAuditLookupPolicy.Query?,
                   val manualFields:List<TagReviewPolicy.Item> = emptyList(),val written:Set<String> = emptySet(),
                   val alreadyCurrent:Set<String> = emptySet()) {
        val canLookup get()=query!=null
        val items=TagReviewPolicy.withManualFields(TagReviewPolicy.items(track,findings,TagApplyPolicy.fields.toSet())
            .filterNot { it.key.field in written },manualFields)

        fun verified(fields:Map<String,String>,current:Boolean=false):Row {
            val t=track
            val updated=t.copy(title=fields["Title"] ?: t.title, artist=fields["Artist"] ?: t.artist,
                album=fields["Album"] ?: t.album, albumArtist=fields["Album artist"] ?: t.albumArtist,
                genre=fields["Genre"] ?: t.genre, composer=fields["Composer"] ?: t.composer,
                year=fields["Year"]?.toInt() ?: t.year, rawRemixer=fields["Remixer"] ?: t.rawRemixer)
            return copy(track=updated,query=null,written=written+fields.keys,
                alreadyCurrent=if(current) alreadyCurrent+fields.keys else alreadyCurrent-fields.keys,
                findings=findings.filterNot { it.field in fields },
                manualFields=manualFields.filterNot { it.key.field in fields })
        }
        // Keep the rest of the track and its drafts after file/field undo.
        // Never reselect an edit that the listener has just reversed.
        fun restored(fields:Map<String,String>):Row {
            val result=verified(fields)
            val reviewed=fields.mapNotNull { (name,value) ->
                val previous=TagApplyPolicy.manualField(track,name).finding.before
                if(previous.isEmpty() || previous==value) null
                else TagAuditFinding(name,value,previous,"Restored from history. Review before applying again.",TagAuditConfidence.REVIEW)
            }
            return result.copy(written=written-fields.keys,alreadyCurrent=alreadyCurrent-fields.keys,
                findings=result.findings+reviewed)
        }
    }
    data class Snapshot(val rows:List<Row>,val base:List<Row>,val chosen:Set<String>,val category:Category,
        val position:Int,val offset:Int,val selected:Set<Key>,val ignored:Set<Key>,val manual:Map<Key,String>,
        val ai:Map<Key,TagAiReviewPolicy.Draft>,val outcomes:Map<String,String>,val summary:String)

    // Never let an older combined review reintroduce out-of-scope writes.
    fun scoped(s:Snapshot,genre:Boolean):Snapshot {
        val fields=TagApplyPolicy.checkerFields(genre)
        fun owns(k:Key)=k.field in fields
        fun project(rows:List<Row>)=rows.map { r ->
            if(r.written.all { it in fields } && r.alreadyCurrent.all { it in fields } &&
                r.findings.all { it.field in fields } && r.manualFields.all { owns(it.key) }) r
            else r.copy(written=r.written.intersect(fields),alreadyCurrent=r.alreadyCurrent.intersect(fields),
                findings=r.findings.filter { it.field in fields },manualFields=r.manualFields.filter { owns(it.key) })
        }
        val rows=project(s.rows)
        return s.copy(rows=rows,base=if(s.rows===s.base) rows else project(s.base),
            chosen=s.chosen.intersect(fields),selected=s.selected.filterTo(hashSetOf(),::owns),
            ignored=s.ignored.filterTo(hashSetOf(),::owns),manual=s.manual.filterKeys(::owns),ai=s.ai.filterKeys(::owns))
    }

    // A rescan may change the explanation or confidence (notably after undo).
    // Only carry decisions for the same file, field, value and local proposal.
    fun retainedIgnores(previous:Snapshot?,fresh:List<Row>):Set<Key> {
        if(previous==null || previous.ignored.isEmpty()) return emptySet()
        val keys=previous.ignored.filterTo(hashSetOf()) { key ->
            key !in previous.manual && previous.ai[key]?.keep!=false
        }
        val ids=keys.mapTo(hashSetOf()) { it.track }
        val old=previous.rows.filter { it.track.key in ids }.associateBy { it.track.key }
        val keep=mutableSetOf<Key>()
        for(row in fresh) {
            val t=row.track
            val prior=old[t.key] ?: continue
            val p=prior.track
            if(t.filename!=p.filename || t.testWriteProof!=p.testWriteProof ||
                (t.testWriteProof.isNullOrBlank() && (t.folder.isBlank() || t.folder!=p.folder))) continue
            for(item in row.items) {
                if(item.manualOnly || item.key !in keys) continue
                val was=prior.items.singleOrNull { it.key==item.key && !it.manualOnly }?.finding ?: continue
                val now=item.finding
                if(was.before==now.before && was.proposed==now.proposed && was.remove==now.remove)
                    keep.add(item.key)
            }
        }
        return keep
    }

    private fun DataOutputStream.str(value:String?) {
        if(value==null) { writeInt(-1); return }
        val bytes=value.toByteArray()
        writeInt(bytes.size)
        write(bytes)
    }
    private fun DataInputStream.str():String? {
        val n=readInt()
        if(n == -1) return null
        require(n in 0..4_194_304)
        return String(ByteArray(n).also { readFully(it) },Charsets.UTF_8)
    }
    private fun DataInputStream.value()=requireNotNull(str())
    private fun DataInputStream.count(max:Int=100000)=readInt().also { require(it in 0..max) }
    private fun DataOutputStream.findings(items:List<TagAuditFinding>) {
        writeInt(items.size)
        for(f in items) {
            str(f.field); str(f.before); str(f.proposed); str(f.reason)
            writeBoolean(f.confidence==TagAuditConfidence.REVIEW); writeBoolean(f.remove)
        }
    }
    private fun DataInputStream.findings()=List(count(512)) {
        TagAuditFinding(value(),value(),str(),value(),if(readBoolean()) TagAuditConfidence.REVIEW else TagAuditConfidence.CLEAR_TEXT,readBoolean())
    }
    fun save(file:File,s:Snapshot) {
        val tmp=File.createTempFile("review-",".tmp",file.parentFile)
        try {
            DataOutputStream(BufferedOutputStream(GZIPOutputStream(tmp.outputStream().buffered()))).use { o ->
                o.writeInt(3)
                o.str(s.category.name); o.writeInt(s.position); o.writeInt(s.offset); o.str(s.summary)
                o.writeInt(s.chosen.size); s.chosen.forEach { o.str(it) }
                val base=s.base.associateBy { it.track.key }
                o.writeInt(s.rows.size)
                for(r in s.rows) {
                    val t=r.track
                    with(o) {
                        str(t.key); str(t.filename); str(t.title); str(t.artist); str(t.album); str(t.genre)
                        str(t.albumArtist); str(t.composer); writeInt(t.year); str(t.folder); writeBoolean(t.yearIndexed)
                        str(t.rawRemixer); str(t.testWriteProof); str(t.dateAdded?.toString()); str(t.fileModified?.toString())
                        str(r.query?.artist); r.query?.let { str(it.title); str(it.evidence) }
                        str(s.outcomes[t.key])
                        writeInt(r.written.size); r.written.forEach { str(it) }
                        writeInt(r.alreadyCurrent.size); r.alreadyCurrent.forEach { str(it) }
                        findings(r.findings)
                        val original=base[t.key]?.findings
                        writeBoolean(original!=null && original!=r.findings)
                        if(original!=null && original!=r.findings) findings(original)
                    }
                }
                val keys=s.selected+s.ignored+s.manual.keys+s.ai.keys
                o.writeInt(keys.size)
                for(k in keys) {
                    o.str(k.track); o.str(k.field); o.writeBoolean(k in s.selected); o.writeBoolean(k in s.ignored)
                    o.str(s.manual[k]); o.str(s.ai[k]?.note); o.writeBoolean(s.ai[k]?.solved==true)
                }
            }
            Files.move(tmp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }
    fun load(file:File):Snapshot=DataInputStream(BufferedInputStream(GZIPInputStream(file.inputStream().buffered()))).use { input ->
        with(input) {
            val version=readInt(); require(version in 1..3)
            val category=Category.valueOf(value())
            val position=readInt(); val offset=readInt(); val summary=value()
            val fields=List(count(8)) { value() }.toSet()
            val outcomes=mutableMapOf<String,String>()
            val base=mutableListOf<Row>()
            val rows=List(count()) {
                val t=TagAuditTrack(value(),value(),value(),value(),value(),value(),value(),value(),readInt(),
                    folder=value(),yearIndexed=readBoolean(),rawRemixer=str(),testWriteProof=str(),
                    dateAdded=str()?.toLong(),fileModified=str()?.toLong())
                val query=str()?.let { TagAuditLookupPolicy.Query(it,value(),value()) }
                str()?.let { outcomes[t.key]=it }
                val written=if(version>=2) List(count(8)){ value() }.toSet() else emptySet()
                val current=if(version>=3) List(count(8)){ value() }.toSet() else emptySet()
                require(written.containsAll(current))
                val row=Row(t,findings(),query,written=written,alreadyCurrent=current)
                base.add(if(readBoolean()) row.copy(findings=findings()) else row)
                row
            }
            val selected=mutableSetOf<Key>(); val ignored=mutableSetOf<Key>()
            val drafts=mutableMapOf<Key,String>(); val ai=mutableMapOf<Key,TagAiReviewPolicy.Draft>()
            repeat(count(800000)) {
                val k=Key(value(),value())
                if(readBoolean()) selected.add(k)
                if(readBoolean()) ignored.add(k)
                val draft=str()
                if(draft!=null) drafts[k]=draft
                val note=str(); val solved=readBoolean()
                if(note!=null) ai[k]=TagAiReviewPolicy.Draft(k,draft,note,solved)
            }
            require(read()==-1)
            Snapshot(withDrafts(rows,drafts),base,fields,category,position,offset,selected,ignored,drafts,ai,outcomes,summary)
        }
    }
    fun withDrafts(rows:List<Row>,drafts:Map<Key,String>):List<Row> {
        val byTrack=drafts.keys.groupBy { it.track }
        return rows.map { r ->
            val extras=byTrack[r.track.key].orEmpty().filter { key -> r.items.none { it.key==key && !it.manualOnly } }
            if(extras.isEmpty() && r.manualFields.isEmpty()) r
            else r.copy(manualFields=extras.map { TagApplyPolicy.manualField(r.track,it.field) })
        }
    }

    data class Import(val snapshot:Snapshot,val matched:Int,val skipped:Int)
    fun importZip(input:InputStream,s:Snapshot,genre:Boolean,step:(Int)->Unit={}):Import {
        val byId=s.rows.associateBy { it.track.key }
        val selected=s.selected.toMutableSet(); val ignored=s.ignored.toMutableSet()
        val drafts=s.manual.toMutableMap(); val ai=s.ai.toMutableMap()
        val seen=hashSetOf<Key>()
        var matched=0; var skipped=0
        ZipInputStream(input.buffered()).use { zip ->
            require(zip.nextEntry?.name=="tag-review.jsonl")
            val reader=zip.bufferedReader()
            val line=StringBuilder()
            var total=0
            fun next():JSONObject? {
                line.setLength(0)
                while(true) {
                    val c=reader.read()
                    if(c<0 || c==10) break
                    require(++total<=128*1024*1024 && line.length<262144)
                    line.append(c.toChar())
                }
                return if(line.isEmpty()) null else JSONObject(line.toString())
            }
            val header=requireNotNull(next())
            require(header.getBoolean("genreMode")==genre && header.has("revision") && header.has("requested"))
            while(true) {
                if(seen.size%128==0) step(seen.size)
                val j=next() ?: break
                if(!j.has("field") && j.optString("type").endsWith("_checked_without_finding")) continue
                val k=Key(j.getString("id"),j.getString("field"))
                require(seen.size<800000 && seen.add(k) && k.field in TagApplyPolicy.fields )
                if(k.field !in TagApplyPolicy.checkerFields(genre)) { skipped++; continue }
                val r=byId[k.track]
                val t=r?.track
                if(r==null || t==null || TagApplyPolicy.unsupportedFormat(t) || t.filename!=j.getString("filename") || t.title!=j.getString("title") ||
                    t.artist!=j.getString("artist") || t.album!=j.getString("album") ||
                    (!j.isNull("identity") && j.getString("identity")!=t.testWriteProof)) { skipped++; continue }
                val item=r.items.firstOrNull { it.key==k } ?: TagApplyPolicy.manualField(t,k.field)
                val proposal=if(j.isNull("proposed")) null else j.getString("proposed")
                if(item.finding.before!=j.getString("before") || item.finding.proposed!=proposal) { skipped++; continue }
                val value=if(j.isNull("manual")) null else j.getString("manual")
                if(value!=null) require((value.isEmpty() && k.field in setOf("Remixer","Genre")) ||
                    (TagReviewPolicy.manualValue(k.field,value)==value && value!=item.finding.before))
                if(item.manualOnly && value==null) { skipped++; continue }
                val category=Category.valueOf(j.getString("category"))
                val note=if(j.isNull("aiReviewNote")) null else j.getString("aiReviewNote").also { require(it.length<=4096) }
                if(value!=null) drafts[k]=value else drafts.remove(k)
                if(note!=null) ai[k]=TagAiReviewPolicy.Draft(k,value,note,category==Category.AI_SOLVED) else ai.remove(k)
                if(category==Category.IGNORED) ignored.add(k) else ignored.remove(k)
                if(j.getBoolean("selected") && k !in ignored && (note==null || value!=null)) selected.add(k) else selected.remove(k)
                matched++
            }
            require(reader.read()==-1 && zip.nextEntry==null && matched>0)
        }
        return Import(s.copy(rows=withDrafts(s.rows,drafts),manual=drafts,ai=ai,ignored=ignored,selected=selected),matched,skipped)
    }
}
