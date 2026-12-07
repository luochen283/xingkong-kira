package dev.planetarium.sky.capabilities.storage

import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/**
 * Coroutine-friendly per-plugin Read-Write Quiesce Lock ensuring Point-in-Time Snapshot Isolation:
 * - Normal storage/KV/DB mutations acquire a shared writer-activity lease ([withMutationLease]).
 *   Multiple concurrent mutations to the same plugin proceed in parallel unless a snapshot
 *   quiesce barrier is waiting or active.
 * - Hot Snapshot / Cold `.mkbak` Export / Restore acquires an exclusive quiesce barrier
 *   ([withExclusiveQuiesce]), blocking new mutations and waiting until all in-flight mutations
 *   complete so database + encrypted files are captured at one consistent point in time.
 * - Multi-plugin quiesce acquires locks in lexicographical order to guarantee zero deadlocks.
 */
class SnapshotQuiesceRegistry {

    private class PluginQuiesceSlot {
        val monitor = Any()
        var activeMutations: Int = 0
        var waitingQuiesce: Int = 0
        var quiesceActive: Boolean = false
        val mutationWaiters = ArrayDeque<CompletableDeferred<Unit>>()
        val quiesceWaiters = ArrayDeque<CompletableDeferred<Unit>>()
    }

    private val slots = ConcurrentHashMap<String, PluginQuiesceSlot>()

    private fun slotFor(pluginId: String): PluginQuiesceSlot =
        slots.computeIfAbsent(pluginId) { PluginQuiesceSlot() }

    suspend fun <T> withMutationLease(pluginId: String, block: suspend () -> T): T {
        val slot = slotFor(pluginId)
        acquireMutation(slot)
        return try {
            block()
        } finally {
            releaseMutation(slot)
        }
    }

    suspend fun <T> withExclusiveQuiesce(pluginIds: Collection<String>, block: suspend () -> T): T {
        val orderedIds = pluginIds.filter { it.isNotBlank() }.toSortedSet().toList()
        if (orderedIds.isEmpty()) return block()
        val acquired = ArrayList<PluginQuiesceSlot>(orderedIds.size)
        return try {
            for (pid in orderedIds) {
                val slot = slotFor(pid)
                acquireQuiesce(slot)
                acquired.add(slot)
            }
            block()
        } finally {
            for (i in acquired.lastIndex downTo 0) {
                releaseQuiesce(acquired[i])
            }
        }
    }

    private suspend fun acquireMutation(slot: PluginQuiesceSlot) {
        while (true) {
            val waiter: CompletableDeferred<Unit>? = synchronized(slot.monitor) {
                if (!slot.quiesceActive && slot.waitingQuiesce == 0) {
                    slot.activeMutations += 1
                    null
                } else {
                    CompletableDeferred<Unit>().also { slot.mutationWaiters.addLast(it) }
                }
            }
            if (waiter == null) return
            waiter.await()
        }
    }

    private fun releaseMutation(slot: PluginQuiesceSlot) {
        val nextQuiesce: CompletableDeferred<Unit>? = synchronized(slot.monitor) {
            slot.activeMutations = (slot.activeMutations - 1).coerceAtLeast(0)
            if (slot.activeMutations == 0 && !slot.quiesceActive && slot.quiesceWaiters.isNotEmpty()) {
                slot.quiesceWaiters.removeFirst()
            } else {
                null
            }
        }
        nextQuiesce?.complete(Unit)
    }

    private suspend fun acquireQuiesce(slot: PluginQuiesceSlot) {
        var countedAsWaiting = false
        try {
            while (true) {
                val waiter: CompletableDeferred<Unit>? = synchronized(slot.monitor) {
                    if (!countedAsWaiting) {
                        slot.waitingQuiesce += 1
                        countedAsWaiting = true
                    }
                    if (!slot.quiesceActive && slot.activeMutations == 0) {
                        slot.waitingQuiesce -= 1
                        countedAsWaiting = false
                        slot.quiesceActive = true
                        null
                    } else {
                        CompletableDeferred<Unit>().also { slot.quiesceWaiters.addLast(it) }
                    }
                }
                if (waiter == null) return
                waiter.await()
            }
        } catch (t: Throwable) {
            val toWake = mutableListOf<CompletableDeferred<Unit>>()
            synchronized(slot.monitor) {
                if (countedAsWaiting) {
                    slot.waitingQuiesce = (slot.waitingQuiesce - 1).coerceAtLeast(0)
                }
                if (!slot.quiesceActive && slot.waitingQuiesce == 0) {
                    toWake.addAll(slot.mutationWaiters)
                    slot.mutationWaiters.clear()
                }
            }
            toWake.forEach { it.complete(Unit) }
            throw t
        }
    }

    private fun releaseQuiesce(slot: PluginQuiesceSlot) {
        val toWake = mutableListOf<CompletableDeferred<Unit>>()
        synchronized(slot.monitor) {
            slot.quiesceActive = false
            if (slot.quiesceWaiters.isNotEmpty()) {
                toWake.add(slot.quiesceWaiters.removeFirst())
            } else {
                toWake.addAll(slot.mutationWaiters)
                slot.mutationWaiters.clear()
            }
        }
        toWake.forEach { it.complete(Unit) }
    }
}
