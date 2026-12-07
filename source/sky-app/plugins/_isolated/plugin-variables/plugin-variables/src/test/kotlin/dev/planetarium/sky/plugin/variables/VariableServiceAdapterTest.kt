package dev.planetarium.sky.plugin.variables

import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableFailure
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VariableServiceAdapterTest {
    @Test fun `registration reading updating and stale writes use shared reducer`() = runTest {
        var durable = StateSnapshot()
        val adapter = VariableServiceAdapter(VariableCommitCoordinator(durable) { durable = it })
        assertEquals(VariableResult.Rejected(VariableFailure.UNREGISTERED), adapter.readFor("focus", "focus.count"))
        val initial = adapter.dispatchFor("focus", VariableAction.Register("focus.count", VariableValue.Whole(3))) as VariableResult.Success
        assertEquals(VariableValue.Whole(3), initial.record.value)
        assertTrue(initial.changed)
        val updated = adapter.dispatchFor("focus", VariableAction.Add("focus.count", VariableValue.Whole(2), initial.record.revision)) as VariableResult.Success
        assertEquals(VariableValue.Whole(5), updated.record.value)
        assertEquals(VariableResult.Rejected(VariableFailure.STALE_REVISION), adapter.dispatchFor("focus", VariableAction.Set("focus.count", VariableValue.Whole(6), initial.record.revision)))
        assertEquals(VariableValue.Whole(5), (adapter.readFor("focus", "focus.count") as VariableResult.Success).record.value)
        assertEquals(2L, durable.revision)
        assertEquals(VariableResult.Rejected(VariableFailure.INVALID_KEY), adapter.readFor("other", "focus.count"))
    }

    @Test fun `uncertain commit disables reads and writes until fresh adapter reloads durable state`() = runTest {
        var durable = StateSnapshot()
        val adapter = VariableServiceAdapter(VariableCommitCoordinator(durable) {
            durable = it
            error("outcome unknown")
        })
        val action = VariableAction.Register("focus.count", VariableValue.Whole(3))
        assertEquals(VariableResult.Unavailable, adapter.dispatchFor("focus", action))
        assertEquals(VariableResult.Unavailable, adapter.readFor("focus", "focus.count"))
        assertEquals(VariableResult.Unavailable, adapter.dispatchFor("focus", action))
        val restored = VariableServiceAdapter(VariableCommitCoordinator(durable) { durable = it })
        assertEquals(VariableValue.Whole(3), (restored.readFor("focus", "focus.count") as VariableResult.Success).record.value)
    }
}
