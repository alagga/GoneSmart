package io.github.alagga.gonesmart

import android.content.Context
import android.os.SystemClock
import java.lang.ref.WeakReference
import java.io.File
import java.util.UUID
import java.util.LinkedHashMap

/** Native 4.2.1/95618 WorkManager binding, from l35.Q1/W1 in the verified APK.
 * Enqueue only GMMP's one-track DB-update worker; reuse its native cleanup transaction.
 * Never enqueue TagEditWorker: the file has already been safely staged/written.
 * Poll the native WorkSpec state, not the enqueue acknowledgement. */
internal class TagNativeIndexWorker(context: Context) {
    private val loader=context.classLoader
    private fun type(name:String)=Class.forName(name,false,loader)
    private val dbWorker=type("gonemad.gmmp.work.tag.TagTrackDbUpdateWorker")
    private val dataType=type("androidx.work.b")
    private val dataBuilder=type("androidx.work.b\$a")
    private val requestType=type("us5")
    private val presenterType=type("l35")
    private val modeType=type("p35")
    private val modeField=presenterType.getField("w")
    private val mode=modeType.getField("n")
    private val pairType=type("bk3")
    private val prepare=presenterType.getMethod("Q1",List::class.java,dataBuilder)
    private val workSpec=type("ws5")
    private val specField=requestType.getField("b")
    private val classField=workSpec.getField("c")
    private val inputField=workSpec.getField("e")
    private val trackIds=dataType.getMethod("c",String::class.java)
    private val stringInput=dataType.getMethod("d",String::class.java)
    private val libraryDb=type("gonemad.gmmp.data.database.GMDatabase")
    private val database=libraryDb.getField("l").get(null) ?: error("GMMP library not ready")
    private val cleanupRunnable=type("gr0").getConstructor(Any::class.java,Int::class.javaPrimitiveType!!)
    private val cleanupCallback=type("re").getConstructor(Any::class.java,Int::class.javaPrimitiveType!!)
    private val transaction=libraryDb.getMethod("r",type("tq1"))
    private var presenter:Any?=null
    companion object {
        @Volatile private var observed:Pair<WeakReference<Any>,Long>?=null
        /** Capture only a real, fully constructed native single-track editor. */
        fun observePresenter(value:Any?) {
            if(value?.javaClass?.name!="l35") return
            val state=value.javaClass.getField("w").get(value)
            if(state?.javaClass?.name=="p35" && state.javaClass.getField("n").getInt(state)==4)
                observed=WeakReference(value) to SystemClock.elapsedRealtime()
        }
    }
    fun requirePresenter() {
        if(presenter==null) {
            val capture=observed
            presenter=capture?.takeIf { SystemClock.elapsedRealtime()-it.second<300_000 }?.first?.get()
        }
        val value=presenter
        check(value!=null && presenterType.isInstance(value) && mode.getInt(modeField.get(value))==4) {
            "Open the native GMMP tag editor for one test track, leave it open and switch to GoneSmart"
        }
    }
    private val managerType=type("gs5")
    private val workDbType=type("androidx.work.impl.WorkDatabase")
    private val daoType=type("xs5")
    private val stateType=type("bs5")
    private val manager=managerType.getMethod("e",Context::class.java).invoke(null,context)
        ?: error("GMMP WorkManager unavailable")
    private val enqueue=managerType.getMethod("a",List::class.java)
    private val db=managerType.getField("c").get(manager)
    private val dao=workDbType.getMethod("z").invoke(db)
    private val getState=daoType.getMethod("i",String::class.java)
    private val dataMap=dataBuilder.getField("a")
    private val getId=requestType.getField("a")
    init {
        check(dataMap.type==LinkedHashMap::class.java && prepare.returnType==pairType &&
            specField.type==workSpec && inputField.type==dataType && classField.type==String::class.java &&
            modeField.type==modeType && getId.type==UUID::class.java &&
            getState.returnType==stateType && stateType.isEnum &&
            workDbType.isInstance(db) && daoType.isInstance(dao) &&
            dbWorker.getMethod("doWork").returnType.name=="androidx.work.c\$a")
    }

    private fun state(id:String):String?=(getState.invoke(dao,id) as? Enum<*>)?.name
    private fun terminal(id:String, log:(String)->Unit):String {
        repeat(100) {
            val state=state(id)
            if(state in setOf("SUCCEEDED","FAILED","CANCELLED")) {
                log("native job terminal=$state")
                return state!!
            }
            check(state==null || state in setOf("ENQUEUED","RUNNING","BLOCKED")) { "Unknown native job state" }
            Thread.sleep(250)
        }
        error("Native DB job not terminal; recovery required before another write")
    }
    fun waitOutstanding(journal:TagTestTransaction.Journal,log:(String)->Unit) {
        for(file in journal.dir.listFiles().orEmpty().filter { it.name.startsWith("job-") }) {
            val id=file.name.removePrefix("job-")
            check(UUID.fromString(id).toString()==id)
            terminal(id,log) // failed/cancelled is terminal too; independent readback is still required.
        }
    }

    private fun request(journalId:Long,values:Map<String,String>):Any {
        requirePresenter()
        check(journalId>0 && values.keys==setOf("trackname","artist","album","albumArtist","composer","genre","year"))
        check(values.values.all { it.length<=4096 && '\u0000' !in it })
        val dataBuilderObject=dataBuilder.getConstructor().newInstance()
        @Suppress("UNCHECKED_CAST")
        val map=dataMap.get(dataBuilderObject) as MutableMap<String,Any>
        map.putAll(values)
        // Q1 is the native, side-effect-free request factory. R8 removed the
        // concrete WorkRequest.Builder constructor; do not fabricate one.
        val pair=prepare.invoke(presenter,listOf(journalId),dataBuilderObject)
        val requests=pairType.getField("n").get(pair) as? List<*> ?: error("Native DB request list missing")
        val fileRequests=pairType.getField("o").get(pair) as? List<*> ?: error("Native file request list missing")
        val request=requests.singleOrNull() ?: error("Expected one native DB request")
        val fileRequest=fileRequests.singleOrNull() ?: error("Expected one native file request")
        check(requestType.isInstance(request) && requestType.isInstance(fileRequest))
        val spec=specField.get(request)
        check(classField.get(spec)==dbWorker.name &&
            classField.get(specField.get(fileRequest))=="gonemad.gmmp.work.tag.TagEditWorker")
        val data=inputField.get(spec)
        check((trackIds.invoke(data,"trackIds") as? LongArray)?.contentEquals(longArrayOf(journalId))==true)
        check(values.all { (key,value) -> stringInput.invoke(data,key)==value })
        return request // discard native file worker; the staged MP3 is already written.
    }
    fun preflight(id:Long,values:Map<String,String>) { request(id,values) }
    private fun run(journal:TagTestTransaction.Journal,request:Any,phase:String,log:(String)->Unit) {
        val id=(getId.get(request) as UUID).toString()
        // Record the exact work id before the asynchronous enqueue. Recovery must
        // never overtake a job that may still write the candidate index values.
        TagTestTransaction.writeSynced(File(journal.dir,"job-$id"),phase.toByteArray(Charsets.UTF_8))
        log("native $phase job submitted")
        enqueue.invoke(manager,listOf(request))
        check(terminal(id,log)=="SUCCEEDED") { "Native $phase job failed" }
    }
    fun update(journal:TagTestTransaction.Journal,values: Map<String,String>,phase:String,log:(String)->Unit) {
        run(journal,request(journal.id,values),phase,log)
    }
    fun cleanup(log:(String)->Unit) {
        // Exact synchronous native TagDbCleanupWorker.doWork transaction:
        // Room.r(re(gr0(GMDatabase, 0), 4)). No SQL or reconstructed DAO writes.
        check(libraryDb.getField("l").get(null)===database)
        val runnable=cleanupRunnable.newInstance(database,0)
        check(runnable is Runnable)
        val callback=cleanupCallback.newInstance(runnable,4)
        transaction.invoke(database,callback)
        log("native orphan cleanup transaction completed")
    }
}
