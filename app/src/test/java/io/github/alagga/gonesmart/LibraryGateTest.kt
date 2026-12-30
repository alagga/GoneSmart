package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.*

class LibraryGateTest {
    @Test fun pauseExcludesIdleTimeAndCancelReleasesWaitingWorker() {
        val gate=LibraryGate()
        val executor=Executors.newSingleThreadExecutor()
        try {
            gate.command("Pause",2000)
            gate.command("Pause",3000)
            val waiting=executor.submit<Boolean> { gate.proceed() }
            assertThrows(TimeoutException::class.java) { waiting.get(50,TimeUnit.MILLISECONDS) }
            assertEquals(2000L,gate.active(7500))
            gate.command("Resume",8000)
            assertTrue(waiting.get(2,TimeUnit.SECONDS))
            assertEquals(3000L,gate.active(9000))
            gate.command("Pause",9100)
            val stopped=executor.submit<Boolean> { gate.proceed() }
            gate.command("Cancel",9200)
            gate.command("Resume",9300)
            assertFalse(stopped.get(2,TimeUnit.SECONDS))
            assertFalse(gate.proceed())
        } finally { executor.shutdownNow() }
    }

    @Test fun estimateOnlyForMeasuredProgress() {
        assertEquals("",LibraryGate.stats(0,0,5000))
        assertEquals("0 / 10",LibraryGate.stats(0,10,5000))
        assertEquals("5 / 10 · 2.5/s · ~0:02",LibraryGate.stats(5,10,2000))
        assertEquals("10 / 10",LibraryGate.stats(10,10,5000))
    }
}
