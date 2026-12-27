package io.github.alagga.gonesmart

import java.io.EOFException
import java.io.FileNotFoundException
import java.io.InterruptedIOException
import java.nio.BufferUnderflowException
import java.util.concurrent.CancellationException

/** Only the host knows when it is safe to advance. No deduction from exception text. */
internal object TagBatchFailure {
    enum class Phase { PREPARING, STAGING, UNTOUCHED, RESTORED }

    fun canContinue(command:String,reply:String):Boolean =
        (command=="library-apply" || command=="library-undo") &&
            (reply.startsWith("skipped:") || reply.startsWith("rolled-back:"))

    fun reply(command:String,phase:Phase,failure:Exception,diagnostic:String):String? {
        if((command!="library-apply" && command!="library-undo") || phase==Phase.STAGING || Thread.currentThread().isInterrupted) return null
        var cause:Throwable?=failure
        var depth=0
        while(cause!=null) {
            if(++depth>12 || cause is InterruptedException || cause is InterruptedIOException ||
                cause is CancellationException || cause is Error) return null
            cause=cause.cause
        }
        val reason=when(failure) {
            is FileNotFoundException -> "MP3 missing or inaccessible"
            is EOFException, is BufferUnderflowException, is IndexOutOfBoundsException,
            is NegativeArraySizeException -> "Incomplete or invalid MP3 data"
            is IllegalArgumentException,is IllegalStateException ->
                failure.message?.take(180)?.takeUnless { it=="Failed requirement." || it=="Check failed." }
                    ?: "Tag validation failed"
            else -> if(phase==Phase.RESTORED || phase==Phase.UNTOUCHED) "File update failed" else return null
        }
        return when(phase) {
            Phase.PREPARING -> "skipped:$reason · $diagnostic"
            Phase.UNTOUCHED -> "skipped:$reason · No write started · $diagnostic"
            Phase.RESTORED -> "rolled-back:$reason · Original restored and verified · $diagnostic"
            Phase.STAGING -> null
        }
    }
}
