package io.github.alagga.gonesmart

import io.github.alagga.gonesmart.TagBatchFailure.Phase
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.util.concurrent.CancellationException

class TagBatchFailureTest {
    private fun reply(phase:Phase,failure:Exception,command:String="library-apply")=
        TagBatchFailure.reply(command,phase,failure,"diagnostic")

    @Test fun continueOnlyWithKnownOutcome() {
        val error=IllegalStateException("File timestamp changed")
        assertNull(reply(Phase.STAGING,error))
        assertTrue(reply(Phase.UNTOUCHED,error)!!.startsWith("skipped:"))
        assertTrue(reply(Phase.RESTORED,error)!!.startsWith("rolled-back:"))
        assertTrue(reply(Phase.RESTORED,error,"library-undo")!!.startsWith("rolled-back:"))
        assertNull(reply(Phase.RESTORED,error,"library-recover"))
        assertNull(reply(Phase.STAGING,IllegalStateException("Original restored and verified")))
        assertNull(reply(Phase.PREPARING,IOException("storage failure")))
        assertNull(reply(Phase.PREPARING,SecurityException()))
        for(phase in Phase.values()) {
            assertNull(reply(phase,InterruptedIOException()))
            assertNull(reply(phase,CancellationException()))
            assertNull(reply(phase,IllegalStateException(InterruptedException())))
        }
    }

    @Test fun undoContinuesPastRejectedFileButStopsOnUncertainOutcome() {
        val cmd="library-undo"
        val error=IllegalStateException("Check failed.")
        val completed=mutableListOf<Int>()
        for(i in 1..15) {
            val result=if(i==9) reply(Phase.PREPARING,error,cmd) ?: break else "verified"
            if(TagBatchFailure.canContinue(cmd,result)) continue
            assertEquals("verified",result)
            completed.add(i)
        }
        assertEquals((1..15).filter { it!=9 },completed)
        for(phase in listOf(Phase.UNTOUCHED,Phase.RESTORED))
            assertTrue(TagBatchFailure.canContinue(cmd,reply(phase,IOException(),cmd)!!))
        assertNull(reply(Phase.STAGING,error,cmd))
        assertNull(reply(Phase.PREPARING,CancellationException(),cmd))
        assertFalse(TagBatchFailure.canContinue(cmd,"pending"))
        assertFalse(TagBatchFailure.canContinue("library-recover","skipped:error"))
    }

    @Test fun isolatedFailureDoesNotDropRemainingGenreSelections() {
        for((phase,cause) in listOf(Phase.PREPARING to EOFException(),
            Phase.PREPARING to FileNotFoundException("/private/path"),
            Phase.UNTOUCHED to IllegalStateException("Library changed during staging"),
            Phase.RESTORED to IOException("write failed"))) {
            val processed=mutableListOf<Int>()
            for(i in 1..2277) {
                if(i==1546) {
                    val response=reply(phase,cause) ?: break
                    assertFalse(response.contains("/private/path"))
                    if(response.startsWith("skipped:") || response.startsWith("rolled-back:")) continue
                }
                processed.add(i)
            }
            assertEquals((1..2277).filter { it!=1546 },processed)
        }
    }
}
