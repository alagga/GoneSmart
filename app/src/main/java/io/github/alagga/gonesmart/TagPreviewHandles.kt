package io.github.alagga.gonesmart

import java.io.FileInputStream
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Keep the removable-storage inode alive briefly after a full preview read.
 * No getter: a retained descriptor can never supply bytes or authorize a write.
 * Apply always resolves the current path and validates its live contents. */
internal class TagPreviewHandles(private val limit:Int=32, private val ttlMs:Long=180_000) {
    init { require(limit>0 && ttlMs>0) }
    private val handles=linkedMapOf<String,FileInputStream>()
    private var batch:String?=null
    private val timer=ScheduledThreadPoolExecutor(1) { work ->
        Thread(work,"GoneSmart-PreviewExpiry").apply { isDaemon=true }
    }.apply {
        removeOnCancelPolicy=true
        setKeepAliveTime(10,TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }
    private var expiry:java.util.concurrent.ScheduledFuture<*>?=null

    @Synchronized fun retain(group:String,op:String,input:FileInputStream) {
        if(batch!=group) clear()
        batch=group
        handles.put(op,input)?.let { closeQuietly(it) }
        while(handles.size>limit) release(handles.keys.first())
        expiry?.cancel(false)
        val generation=++epoch
        expiry=timer.schedule({ expire(generation) },ttlMs,TimeUnit.MILLISECONDS)
    }

    private var epoch=0L
    @Synchronized private fun expire(generation:Long) {
        if(epoch==generation) clear()
    }
    @Synchronized fun release(op:String):Boolean {
        val input=handles.remove(op) ?: return false
        closeQuietly(input)
        if(handles.isEmpty()) clear()
        return true
    }
    @Synchronized fun clear() {
        epoch++
        expiry?.cancel(false)
        expiry=null
        handles.values.forEach(::closeQuietly)
        handles.clear()
        batch=null
    }
    private fun closeQuietly(input:FileInputStream) {
        try { input.close() } catch(_:java.io.IOException) { }
    }
}
