package dev.planetarium.sky.plugin.variables

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VariableStateReducerTest {
    private val owner = "focus"
    private val key = "focus.count"

    private fun success(result: StateReduction): StateReduction.Success = result as StateReduction.Success
    private fun rejection(result: StateReduction): StateFailure = (result as StateReduction.Rejected).reason
    private fun registered(value: StateValue = StateValue.Whole(0)): StateSnapshot =
        success(VariableStateReducer.reduce(StateSnapshot(), owner, StateAction.Register(key, value))).state

    @Test fun `register is deterministic and leaves old snapshot unchanged`() {
        val before = StateSnapshot()
        val action = StateAction.Register(key, StateValue.Whole(10))
        val first = success(VariableStateReducer.reduce(before, owner, action))
        val second = success(VariableStateReducer.reduce(before, owner, action))
        assertEquals(first, second)
        assertTrue(before.entries.isEmpty())
        assertEquals(1L, first.state.revision)
    }

    @Test fun `repeat registration preserves value and revision`() {
        val initial = registered(StateValue.Whole(1))
        val changed = success(VariableStateReducer.reduce(initial, owner, StateAction.Set(key, StateValue.Whole(9)))).state
        val repeated = success(VariableStateReducer.reduce(changed, owner, StateAction.Register(key, StateValue.Whole(0))))
        assertFalse(repeated.changed)
        assertEquals(changed, repeated.state)
        assertEquals(StateValue.Whole(9), repeated.state.entries[key]?.value)
    }

    @Test fun `different type or version on registration conflicts`() {
        val state = registered()
        assertEquals(StateFailure.REGISTRATION_CONFLICT, rejection(VariableStateReducer.reduce(state, owner, StateAction.Register(key, StateValue.Flag(false)))))
        assertEquals(StateFailure.REGISTRATION_CONFLICT, rejection(VariableStateReducer.reduce(state, owner, StateAction.Register(key, StateValue.Whole(0), 2))))
    }

    @Test fun `owner namespace and unregistered writes are enforced`() {
        val state = registered()
        assertEquals(StateFailure.INVALID_KEY, rejection(VariableStateReducer.reduce(state, "other", StateAction.Set(key, StateValue.Whole(5)))))
        assertEquals(StateFailure.UNREGISTERED, rejection(VariableStateReducer.reduce(state, owner, StateAction.Set("focus.absent", StateValue.Whole(5)))))
    }

    @Test fun `expected record revision prevents stale writes`() {
        val one = registered()
        val two = success(VariableStateReducer.reduce(one, owner, StateAction.Add(key, StateValue.Whole(1), 1))).state
        assertEquals(StateFailure.STALE_REVISION, rejection(VariableStateReducer.reduce(two, owner, StateAction.Set(key, StateValue.Whole(2), 1))))
        assertEquals(StateValue.Whole(1), two.entries[key]?.value)
    }

    @Test fun `numeric overflow and invalid decimals are rejected`() {
        val max = registered(StateValue.Whole(Long.MAX_VALUE))
        assertEquals(StateFailure.OVERFLOW, rejection(VariableStateReducer.reduce(max, owner, StateAction.Add(key, StateValue.Whole(1)))))
        val min = registered(StateValue.Whole(Long.MIN_VALUE))
        assertEquals(StateFailure.OVERFLOW, rejection(VariableStateReducer.reduce(min, owner, StateAction.Add(key, StateValue.Whole(-1)))))
        assertEquals(StateFailure.INVALID_VALUE, rejection(VariableStateReducer.reduce(StateSnapshot(), owner, StateAction.Register(key, StateValue.Decimal(Double.NaN)))))
        val decimal = registered(StateValue.Decimal(Double.MAX_VALUE))
        assertEquals(StateFailure.OVERFLOW, rejection(VariableStateReducer.reduce(decimal, owner, StateAction.Add(key, StateValue.Decimal(Double.MAX_VALUE)))))
    }

    @Test fun `unchanged values do not create a new revision`() {
        val state = registered()
        val result = success(VariableStateReducer.reduce(state, owner, StateAction.Add(key, StateValue.Whole(0))))
        assertFalse(result.changed)
        assertEquals(state, result.state)
    }

    @Test fun `type mismatch and oversized text are rejected`() {
        val state = registered(StateValue.Flag(false))
        assertEquals(StateFailure.TYPE_MISMATCH, rejection(VariableStateReducer.reduce(state, owner, StateAction.Set(key, StateValue.Whole(1)))))
        assertEquals(StateFailure.INVALID_VALUE, rejection(VariableStateReducer.reduce(StateSnapshot(), owner, StateAction.Register(key, StateValue.Text("x".repeat(4097))))))
    }
}
