package dev.planetarium.sky.plugin.variables

/** Pure state calculation only. Caller authentication, storage and effects are outside this file. */
internal sealed interface StateValue {
    data class Whole(val value: Long) : StateValue
    data class Decimal(val value: Double) : StateValue
    data class Flag(val value: Boolean) : StateValue
    data class Text(val value: String) : StateValue
}

internal data class StateRecord(
    val owner: String,
    val typeVersion: Int,
    val value: StateValue,
    val revision: Long,
)

internal data class StateSnapshot(
    val revision: Long = 0,
    val entries: Map<String, StateRecord> = emptyMap(),
)

/** The owner argument is supplied by a trusted gateway, not taken from the action payload. */
internal sealed interface StateAction {
    val key: String

    data class Register(
        override val key: String,
        val initial: StateValue,
        val typeVersion: Int = 1,
    ) : StateAction

    data class Set(
        override val key: String,
        val value: StateValue,
        val expectedRevision: Long? = null,
    ) : StateAction

    data class Add(
        override val key: String,
        val amount: StateValue,
        val expectedRevision: Long? = null,
    ) : StateAction
}

internal enum class StateFailure {
    INVALID_KEY,
    INVALID_VALUE,
    UNREGISTERED,
    FORBIDDEN,
    REGISTRATION_CONFLICT,
    TYPE_MISMATCH,
    STALE_REVISION,
    OVERFLOW,
}

internal sealed interface StateReduction {
    data class Success(val state: StateSnapshot, val changed: Boolean) : StateReduction
    data class Rejected(val reason: StateFailure) : StateReduction
}

internal sealed interface StateBatchReduction {
    data class Success(val state: StateSnapshot, val changed: Boolean) : StateBatchReduction
    data class Rejected(val reason: StateFailure, val index: Int? = null) : StateBatchReduction
}

/**
 * Deterministic reducer. No storage, clock, randomness, callbacks or external access.
 * Snapshots use monotonically increasing revisions; a no-op never advances the revision.
 */
internal object VariableStateReducer {
    private val ownerPattern = Regex("^[a-z][a-z0-9_]{2,31}$")
    private val localKeyPattern = Regex("^[a-z][a-z0-9_]{0,63}$")
    private const val MAX_TEXT_LENGTH = 4096

    /** The caller validates bounds and uniqueness. Every changed key receives one commit revision. */
    fun reduceBatch(previous: StateSnapshot, owner: String, actions: List<StateAction>): StateBatchReduction {
        require(actions.isNotEmpty() && actions.size <= 64 && actions.map { it.key }.toSet().size == actions.size)
        var candidate = previous
        var changed = false
        actions.forEachIndexed { index, action ->
            when (val result = reduce(candidate, owner, action)) {
                is StateReduction.Rejected -> return StateBatchReduction.Rejected(result.reason, index)
                is StateReduction.Success -> if (result.changed) {
                    changed = true
                    // Keep the transaction's base revision while accumulating the candidate.
                    candidate = result.state.copy(revision = previous.revision)
                }
            }
        }
        return StateBatchReduction.Success(
            if (changed) candidate.copy(revision = previous.revision + 1) else previous,
            changed,
        )
    }

    fun reduce(previous: StateSnapshot, authenticatedOwner: String, action: StateAction): StateReduction {
        if (!ownerPattern.matches(authenticatedOwner) ||
            !action.key.startsWith("$authenticatedOwner.") ||
            !localKeyPattern.matches(action.key.removePrefix("$authenticatedOwner."))
        ) return StateReduction.Rejected(StateFailure.INVALID_KEY)

        val old = previous.entries[action.key]
        if (old != null && old.owner != authenticatedOwner) {
            return StateReduction.Rejected(StateFailure.FORBIDDEN)
        }

        if (action is StateAction.Register) {
            if (action.typeVersion < 1 || !isValid(action.initial)) {
                return StateReduction.Rejected(StateFailure.INVALID_VALUE)
            }
            if (old != null) {
                return if (old.typeVersion == action.typeVersion && sameType(old.value, action.initial)) {
                    StateReduction.Success(previous, changed = false)
                } else {
                    StateReduction.Rejected(StateFailure.REGISTRATION_CONFLICT)
                }
            }
            return update(previous, action.key, authenticatedOwner, action.typeVersion, action.initial)
        }

        if (old == null) return StateReduction.Rejected(StateFailure.UNREGISTERED)
        val expected = when (action) {
            is StateAction.Set -> action.expectedRevision
            is StateAction.Add -> action.expectedRevision
            is StateAction.Register -> null
        }
        if (expected != null && expected != old.revision) {
            return StateReduction.Rejected(StateFailure.STALE_REVISION)
        }

        val newValue = when (action) {
            is StateAction.Set -> {
                if (!isValid(action.value)) return StateReduction.Rejected(StateFailure.INVALID_VALUE)
                if (!sameType(old.value, action.value)) return StateReduction.Rejected(StateFailure.TYPE_MISMATCH)
                action.value
            }
            is StateAction.Add -> when {
                old.value is StateValue.Whole && action.amount is StateValue.Whole -> {
                    val a = old.value.value
                    val b = action.amount.value
                    if ((b > 0 && a > Long.MAX_VALUE - b) || (b < 0 && a < Long.MIN_VALUE - b)) {
                        return StateReduction.Rejected(StateFailure.OVERFLOW)
                    }
                    StateValue.Whole(a + b)
                }
                old.value is StateValue.Decimal && action.amount is StateValue.Decimal -> {
                    if (!isValid(action.amount)) return StateReduction.Rejected(StateFailure.INVALID_VALUE)
                    val result = old.value.value + action.amount.value
                    if (!result.isFinite()) return StateReduction.Rejected(StateFailure.OVERFLOW)
                    StateValue.Decimal(result)
                }
                else -> return StateReduction.Rejected(StateFailure.TYPE_MISMATCH)
            }
            is StateAction.Register -> return StateReduction.Rejected(StateFailure.REGISTRATION_CONFLICT)
        }
        if (newValue == old.value) return StateReduction.Success(previous, changed = false)
        return update(previous, action.key, authenticatedOwner, old.typeVersion, newValue)
    }

    private fun update(
        previous: StateSnapshot,
        key: String,
        owner: String,
        typeVersion: Int,
        value: StateValue,
    ): StateReduction {
        if (previous.revision == Long.MAX_VALUE) return StateReduction.Rejected(StateFailure.OVERFLOW)
        val nextRevision = previous.revision + 1
        val entries = previous.entries + (key to StateRecord(owner, typeVersion, value, nextRevision))
        return StateReduction.Success(StateSnapshot(nextRevision, entries), changed = true)
    }

    private fun sameType(left: StateValue, right: StateValue): Boolean = when (left) {
        is StateValue.Whole -> right is StateValue.Whole
        is StateValue.Decimal -> right is StateValue.Decimal
        is StateValue.Flag -> right is StateValue.Flag
        is StateValue.Text -> right is StateValue.Text
    }

    private fun isValid(value: StateValue): Boolean = when (value) {
        is StateValue.Decimal -> value.value.isFinite()
        is StateValue.Text -> value.value.length <= MAX_TEXT_LENGTH
        else -> true
    }
}
