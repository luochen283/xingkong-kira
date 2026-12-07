package dev.planetarium.sky.capabilities.storage

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class SnapshotQuiesceRegistryTest {

    @Test
    fun `concurrent mutations proceed in parallel while exclusive quiesce drains in-flight writers and blocks new ones`() = runTest {
        val registry = SnapshotQuiesceRegistry()
        val activeWriters = AtomicInteger(0)
        val maxConcurrentWriters = AtomicInteger(0)

        val writer1Entered = CompletableDeferred<Unit>()
        val writer2Entered = CompletableDeferred<Unit>()
        val allowWritersFinish = CompletableDeferred<Unit>()
        val quiesceEntered = CompletableDeferred<Unit>()
        val allowQuiesceFinish = CompletableDeferred<Unit>()

        val w1 = async {
            registry.withMutationLease("vocab") {
                val c = activeWriters.incrementAndGet()
                maxConcurrentWriters.updateAndGet { maxOf(it, c) }
                writer1Entered.complete(Unit)
                allowWritersFinish.await()
                activeWriters.decrementAndGet()
            }
        }
        val w2 = async {
            registry.withMutationLease("vocab") {
                val c = activeWriters.incrementAndGet()
                maxConcurrentWriters.updateAndGet { maxOf(it, c) }
                writer2Entered.complete(Unit)
                allowWritersFinish.await()
                activeWriters.decrementAndGet()
            }
        }

        writer1Entered.await()
        writer2Entered.await()
        assertEquals(2, maxConcurrentWriters.get())

        val snapshotJob = async {
            registry.withExclusiveQuiesce(listOf("vocab", "audio")) {
                assertEquals(0, activeWriters.get())
                quiesceEntered.complete(Unit)
                allowQuiesceFinish.await()
                "snapshot-ok"
            }
        }

        // New writer arriving while quiesce is waiting must wait behind snapshotJob
        var writer3RanBeforeSnapshot = false
        val w3 = async {
            registry.withMutationLease("vocab") {
                if (!snapshotJob.isCompleted) writer3RanBeforeSnapshot = true
            }
        }

        assertFalse(quiesceEntered.isCompleted)
        allowWritersFinish.complete(Unit)
        w1.await()
        w2.await()

        quiesceEntered.await()
        assertFalse(w3.isCompleted)

        allowQuiesceFinish.complete(Unit)
        assertEquals("snapshot-ok", snapshotJob.await())
        w3.await()
        assertFalse(writer3RanBeforeSnapshot)
    }
}
