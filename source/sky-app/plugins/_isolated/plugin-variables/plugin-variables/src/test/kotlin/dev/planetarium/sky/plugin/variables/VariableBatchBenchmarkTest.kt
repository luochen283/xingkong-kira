package dev.planetarium.sky.plugin.variables

import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableBatchResult
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exploratory JVM timings only: no real database, no Android, no pass/fail latency threshold. */
class VariableBatchBenchmarkTest {
    @Test fun `report bounded batch costs against a 256 record in memory snapshot`() = runBlocking {
        val adapter = VariableServiceAdapter(VariableCommitCoordinator(StateSnapshot()) { })
        (0 until 256).chunked(64).forEach { group ->
            assertTrue(adapter.dispatchBatchFor("focus", group.map {
                VariableAction.Register("focus.k$it", VariableValue.Whole(0))
            }) is VariableBatchResult.Success)
        }
        for (width in listOf(1, 16, 64)) {
            val actions = (0 until width).map { VariableAction.Add("focus.k$it", VariableValue.Whole(1)) }
            repeat(50) { adapter.dispatchBatchFor("focus", actions) }
            val samples = LongArray(200)
            for (i in samples.indices) {
                val start = System.nanoTime()
                check(adapter.dispatchBatchFor("focus", actions) is VariableBatchResult.Success)
                samples[i] = System.nanoTime() - start
            }
            samples.sort()
            println("M3 in-memory batches width=$width records=256 samples=200 warmup=50 " +
                "p50_us=${samples[99] / 1000} p95_us=${samples[189] / 1000}")
        }
    }
}
