package dev.planetarium.sky

import dev.planetarium.sky.kernel.InMemoryTestCapabilityProvider
import dev.planetarium.sky.kernel.PluginCapabilityProvider
import dev.planetarium.sky.kernel.PluginManager
import dev.planetarium.sky.plugin.variables.VariablesPlugin
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableBatchResult
import dev.planetarium.sky.pluginapi.VariableChainResult
import dev.planetarium.sky.pluginapi.VariableEffectOutput
import dev.planetarium.sky.pluginapi.VariableEffectStep
import dev.planetarium.sky.pluginapi.VariableEffectResult
import dev.planetarium.sky.pluginapi.VariableFailure
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableService
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Real plugin and gateway; durability uses the transaction simulator, not SQLCipher. */
class M3VariableEffectIntegrationTest {
    private class Harness {
        val db = DiagnosticMemoryDatabase()
        private val others = InMemoryTestCapabilityProvider()
        private val capability = object : PluginCapabilityProvider by others {
            override fun databaseFor(meta: PluginManifestMeta): PluginDatabase =
                if (meta.id == "variables") db else others.databaseFor(meta)
        }
        private val meta = PluginManifestMeta("focus", "focus", "dev.planetarium.sky.plugin.focus", 1, false, BackgroundPolicy.None, emptySet())
        lateinit var context: PluginContext
        val manager = PluginManager(entries = listOf(
            PluginIndexEntry(VariablesPlugin().manifest) { VariablesPlugin() },
            PluginIndexEntry(meta) {
                object : Plugin {
                    override val manifest = meta
                    override fun register(registry: PluginRegistry) = Unit
                    override suspend fun activate(context: PluginContext) { this@Harness.context = context }
                    override suspend fun deactivate() = Unit
                }
            },
        ), capabilityProvider = capability)
        suspend fun start(): VariableService {
            manager.bootstrap()
            check(manager.activatePlugin("focus"))
            val service = checkNotNull(context.services.findVariableService())
            check(service.dispatchBatch(listOf(
                VariableAction.Register("focus.source", VariableValue.Whole(1)),
                VariableAction.Register("focus.derived", VariableValue.Whole(2)),
            )) is VariableBatchResult.Success)
            return service
        }
        suspend fun close() {
            check(manager.deactivatePlugin("variables"))
            check(manager.deactivatePlugin("focus"))
        }
    }

    @Test fun `effect returns actions through atomic commit and detects stale asynchronous result`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val slow = async {
                service.runEffect(listOf("focus.source", "focus.derived")) { input ->
                    entered.complete(Unit)
                    release.await()
                    val source = (input.records.getValue("focus.source").value as VariableValue.Whole).value
                    listOf(VariableAction.Set("focus.derived", VariableValue.Whole(source * 2)))
                }
            }
            entered.await()
            assertTrue(service.dispatch(VariableAction.Set("focus.source", VariableValue.Whole(3))) is VariableResult.Success)
            release.complete(Unit)
            assertEquals(VariableEffectResult.Finished(VariableBatchResult.Rejected(VariableFailure.STALE_REVISION)), slow.await())
            val fresh = service.runEffect(listOf("focus.source", "focus.derived")) { input ->
                val source = (input.records.getValue("focus.source").value as VariableValue.Whole).value
                listOf(VariableAction.Set("focus.derived", VariableValue.Whole(source * 2)))
            }
            assertTrue(fresh is VariableEffectResult.Finished && fresh.result is VariableBatchResult.Success)
            val snapshot = service.readSnapshot(listOf("focus.source", "focus.derived")) as VariableBatchResult.Success
            assertEquals(VariableValue.Whole(3), snapshot.records.getValue("focus.source").value)
            assertEquals(VariableValue.Whole(6), snapshot.records.getValue("focus.derived").value)
            h.close()
        }
    }

    @Test fun `failure timeout scope and invalid output never partially change state`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            var calls = 0
            assertEquals(VariableEffectResult.InputFailed(VariableBatchResult.Rejected(VariableFailure.FORBIDDEN, 0)),
                service.runEffect(listOf("other.source")) { calls++; emptyList() })
            assertEquals(0, calls)
            assertEquals(VariableEffectResult.InvalidTimeout, service.runEffect(listOf("focus.source"), 0) { emptyList() })
            assertEquals(VariableEffectResult.Failed, service.runEffect(listOf("focus.source")) { calls++; error("effect failed") })
            assertEquals(1, calls)
            assertEquals(VariableEffectResult.TimedOut, service.runEffect(listOf("focus.source"), 30) { awaitCancellation() })
            assertEquals(VariableEffectResult.Finished(VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH)),
                service.runEffect(listOf("focus.source")) { emptyList() })
            assertEquals(VariableEffectResult.Finished(VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH)),
                service.runEffect(listOf("focus.source")) { List(65) { VariableAction.Add("focus.source", VariableValue.Whole(1)) } })
            assertEquals(VariableEffectResult.Finished(VariableBatchResult.Rejected(VariableFailure.UNREGISTERED, 1)),
                service.runEffect(listOf("focus.source")) {
                    listOf(VariableAction.Set("focus.source", VariableValue.Whole(99)),
                        VariableAction.Add("focus.missing", VariableValue.Whole(1)))
                })
            assertEquals(VariableEffectResult.Finished(VariableBatchResult.Rejected(VariableFailure.FORBIDDEN, 0)),
                service.runEffect(listOf("focus.source")) { listOf(VariableAction.Set("other.x", VariableValue.Whole(1))) })
            val after = service.readSnapshot(listOf("focus.source", "focus.derived")) as VariableBatchResult.Success
            assertEquals(VariableValue.Whole(1), after.records.getValue("focus.source").value)
            assertEquals(VariableValue.Whole(2), after.records.getValue("focus.derived").value)
            h.close()
        }
    }

    @Test fun `effect cannot recursively invoke variable gateway`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            var nested: VariableResult? = null
            val result = service.runEffect(listOf("focus.source")) {
                nested = service.dispatch(VariableAction.Add("focus.source", VariableValue.Whole(1)))
                listOf(VariableAction.Add("focus.source", VariableValue.Whole(1)))
            }
            assertEquals(VariableResult.Reentrant, nested)
            assertTrue(result is VariableEffectResult.Finished && result.result is VariableBatchResult.Success)
            assertEquals(VariableValue.Whole(2), (service.read("focus.source") as VariableResult.Success).record.value)
            h.close()
        }
    }

    @Test fun `stopping provider cancels effect before feedback is committed`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            val entered = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val running = async {
                service.runEffect(listOf("focus.source")) {
                    try { entered.complete(Unit); awaitCancellation() }
                    finally { cancelled.complete(Unit) }
                }
            }
            entered.await()
            assertTrue(h.manager.deactivatePlugin("variables"))
            cancelled.await()
            assertEquals(VariableEffectResult.Stopped, running.await())
            assertEquals(VariableResult.Unavailable, service.read("focus.source"))
            val reloaded = h.context.services.findVariableService()!!
            assertEquals(VariableValue.Whole(1), (reloaded.read("focus.source") as VariableResult.Success).record.value)
            h.close()
        }
    }

    @Test fun `reentrant subscriber feedback publishes one coherent manually derived diamond`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            service.dispatchBatch(listOf(
                VariableAction.Register("focus.left", VariableValue.Whole(2)),
                VariableAction.Register("focus.right", VariableValue.Whole(3)),
                VariableAction.Set("focus.derived", VariableValue.Whole(5)),
            ))
            val keys = listOf("focus.source", "focus.left", "focus.right", "focus.derived")
            val aEvents = Channel<VariableBatchResult.Success>(Channel.UNLIMITED)
            val bEvents = Channel<VariableBatchResult.Success>(Channel.UNLIMITED)
            val go = CompletableDeferred<Unit>()
            val a = launch {
                service.observeSnapshot(keys).take(2).collect { value ->
                    val snap = value as VariableBatchResult.Success
                    aEvents.send(snap)
                    if ((snap.records.getValue("focus.source").value as VariableValue.Whole).value == 1L) {
                        go.await()
                        val result = service.runEffect(keys) { input ->
                            val source = (input.records.getValue("focus.source").value as VariableValue.Whole).value + 1
                            val left = source * 2
                            val right = source * 3
                            listOf(VariableAction.Set("focus.source", VariableValue.Whole(source)),
                                VariableAction.Set("focus.left", VariableValue.Whole(left)),
                                VariableAction.Set("focus.right", VariableValue.Whole(right)),
                                VariableAction.Set("focus.derived", VariableValue.Whole(left + right)))
                        }
                        check(result is VariableEffectResult.Finished && result.result is VariableBatchResult.Success)
                    }
                }
            }
            val b = launch { service.observeSnapshot(keys).take(2).collect { bEvents.send(it as VariableBatchResult.Success) } }
            val firstA = aEvents.receive()
            val firstB = bEvents.receive()
            assertEquals(firstA.revision, firstB.revision)
            go.complete(Unit)
            val nextA = aEvents.receive()
            val nextB = bEvents.receive()
            for (snap in listOf(nextA, nextB)) {
                val source = (snap.records.getValue("focus.source").value as VariableValue.Whole).value
                val left = (snap.records.getValue("focus.left").value as VariableValue.Whole).value
                val right = (snap.records.getValue("focus.right").value as VariableValue.Whole).value
                val total = (snap.records.getValue("focus.derived").value as VariableValue.Whole).value
                assertEquals(2L, source)
                assertEquals(source * 2, left)
                assertEquals(source * 3, right)
                assertEquals(left + right, total)
                assertTrue(snap.revision > firstA.revision)
                assertTrue(snap.records.values.all { it.revision == snap.revision })
            }
            a.join(); b.join()
            h.close()
        }
    }

    @Test fun `managed chains detect direct and indirect cycles with committed prefix`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            fun stage(id: String, next: String?) = VariableEffectStep(id, listOf("focus.source")) {
                VariableEffectOutput(listOf(VariableAction.Add("focus.source", VariableValue.Whole(1))), next)
            }
            val direct = service.runEffectChain("a", listOf(stage("a", "a"))) as VariableChainResult.Cycle
            assertEquals("a", direct.nextStage)
            assertEquals(listOf("a"), direct.commits.map { it.stageId })
            val indirect = service.runEffectChain("a", listOf(stage("a", "b"), stage("b", "a"))) as VariableChainResult.Cycle
            assertEquals("a", indirect.nextStage)
            assertEquals(listOf("a", "b"), indirect.commits.map { it.stageId })
            assertEquals(VariableValue.Whole(4), (service.read("focus.source") as VariableResult.Success).record.value)
            h.close()
        }
    }

    @Test fun `chain budget missing stage and later failure report partial commits`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            fun stage(id: String, next: String?) = VariableEffectStep(id, listOf("focus.source")) {
                VariableEffectOutput(listOf(VariableAction.Add("focus.source", VariableValue.Whole(1))), next)
            }
            val budget = service.runEffectChain("a", listOf(stage("a", "b"), stage("b", "c"), stage("c", null)), maxSteps = 2) as VariableChainResult.BudgetExceeded
            assertEquals("c", budget.nextStage)
            assertEquals(listOf("a", "b"), budget.commits.map { it.stageId })
            val missing = service.runEffectChain("a", listOf(stage("a", "no_such_stage"))) as VariableChainResult.MissingStage
            assertEquals("no_such_stage", missing.nextStage)
            assertEquals(1, missing.commits.size)
            val bad = VariableEffectStep("b", listOf("focus.source")) {
                VariableEffectOutput(listOf(VariableAction.Add("focus.source", VariableValue.Whole(9)),
                    VariableAction.Add("focus.missing", VariableValue.Whole(1))))
            }
            val failed = service.runEffectChain("a", listOf(stage("a", "b"), bad)) as VariableChainResult.StageFailed
            assertEquals("b", failed.stageId)
            assertEquals(listOf("a"), failed.commits.map { it.stageId })
            assertEquals(VariableEffectResult.Finished(VariableBatchResult.Rejected(VariableFailure.UNREGISTERED, 1)), failed.result)
            assertEquals(VariableValue.Whole(5), (service.read("focus.source") as VariableResult.Success).record.value)
            h.close()
        }
    }

    @Test fun `chain admission is bounded and slots are released on cancellation`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            val ready = Channel<Unit>(Channel.UNLIMITED)
            val waiting = VariableEffectStep("waiting", listOf("focus.source")) {
                ready.send(Unit)
                awaitCancellation()
            }
            val jobs = (1..16).map { async { service.runEffectChain("waiting", listOf(waiting)) } }
            repeat(16) { ready.receive() }
            assertEquals(VariableChainResult.Busy, service.runEffectChain("waiting", listOf(waiting)))
            jobs.first().cancelAndJoin()
            val done = VariableEffectStep("done", listOf("focus.source")) {
                VariableEffectOutput(listOf(VariableAction.Add("focus.source", VariableValue.Whole(1))))
            }
            assertTrue(service.runEffectChain("done", listOf(done)) is VariableChainResult.Completed)
            jobs.drop(1).forEach { it.cancelAndJoin() }
            h.close()
        }
    }

    @Test fun `cancelling caller before effect result leaves state intact`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            val entered = CompletableDeferred<Unit>()
            val running = async {
                service.runEffect(listOf("focus.source")) {
                    entered.complete(Unit)
                    awaitCancellation()
                }
            }
            entered.await()
            running.cancelAndJoin()
            assertEquals(VariableValue.Whole(1), (service.read("focus.source") as VariableResult.Success).record.value)
            h.close()
        }
    }
}
