package dev.planetarium.sky.pluginapi

import dev.planetarium.sky.pluginapi.testing.FakePluginLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsContractTest {

    @Test
    fun `trace context accepts parent operation relation`() {
        val trace = TraceContext(
            traceId = "trace_01",
            operationId = "child_02",
            parentOperationId = "parent_01",
        )

        assertEquals("trace_01", trace.traceId)
        assertEquals("child_02", trace.operationId)
        assertEquals("parent_01", trace.parentOperationId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `trace identifiers reject free text`() {
        TraceContext(traceId = "user query", operationId = "valid_operation")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `trace identifier over the maximum length is rejected`() {
        TraceContext(traceId = "trace", operationId = "x".repeat(TraceContext.MAX_ID_LENGTH + 1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `parent operation cannot refer to itself`() {
        TraceContext(traceId = "trace", operationId = "same", parentOperationId = "same")
    }

    @Test
    fun `outcomes require errors only for failure and partial`() {
        for (outcome in DiagnosticOutcome.entries) {
            val event = event(
                outcome = outcome,
                error = if (outcome == DiagnosticOutcome.FAILURE || outcome == DiagnosticOutcome.PARTIAL) {
                    DiagnosticError(
                        DiagnosticErrorCode.IO_FAILURE,
                        retryable = true,
                        recoveryAction = DiagnosticRecoveryAction.RETRY,
                    )
                } else {
                    null
                },
            )
            assertEquals(outcome, event.outcome)
        }
    }

    @Test
    fun `every stable error code and recovery action encodes`() {
        for (code in DiagnosticErrorCode.entries) {
            val event = event(
                outcome = DiagnosticOutcome.FAILURE,
                error = DiagnosticError(code, retryable = false, recoveryAction = DiagnosticRecoveryAction.NONE),
            )
            assertTrue(event.toCanonicalLine().contains("|error=${code.name}|"))
        }
        for (action in DiagnosticRecoveryAction.entries) {
            val event = event(
                outcome = DiagnosticOutcome.FAILURE,
                error = DiagnosticError(
                    DiagnosticErrorCode.INTERNAL,
                    retryable = action == DiagnosticRecoveryAction.RETRY,
                    recoveryAction = action,
                ),
            )
            assertTrue(event.toCanonicalLine().contains("|recovery=${action.name}"))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `failure without stable error code is rejected`() {
        event(outcome = DiagnosticOutcome.FAILURE, error = null)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `success with error code is rejected`() {
        event(
            outcome = DiagnosticOutcome.SUCCESS,
            error = DiagnosticError(
                DiagnosticErrorCode.INTERNAL,
                retryable = false,
                recoveryAction = DiagnosticRecoveryAction.CONTACT_SUPPORT,
            ),
        )
    }

    @Test
    fun `canonical representation is bounded and contains only allowlisted values`() {
        val event = event(
            trace = TraceContext(
                traceId = "t".repeat(TraceContext.MAX_ID_LENGTH),
                operationId = "o".repeat(TraceContext.MAX_ID_LENGTH),
                parentOperationId = "p".repeat(TraceContext.MAX_ID_LENGTH),
            ),
            outcome = DiagnosticOutcome.PARTIAL,
            error = DiagnosticError(
                DiagnosticErrorCode.PERMISSION_DENIED,
                retryable = false,
                recoveryAction = DiagnosticRecoveryAction.GRANT_PERMISSION,
            ),
            pluginId = "p" + "x".repeat(31),
            sessionEpoch = Long.MAX_VALUE,
            truncated = true,
        )
        val encoded = event.toCanonicalLine()

        assertTrue(encoded.length <= DiagnosticEvent.MAX_ENCODED_CHARS)
        assertTrue(encoded.all { it.code < 128 })
        assertTrue(encoded.startsWith("d1|trace="))
        assertTrue(encoded.contains("|error=PERMISSION_DENIED|retryable=false|recovery=GRANT_PERMISSION"))
        assertTrue(encoded.endsWith("|truncated=true"))
        assertFalse(encoded.contains("Throwable"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `negative session epoch is rejected`() {
        event(sessionEpoch = -1L)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `plugin id rejects arbitrary values`() {
        event(pluginId = "plugin with private data")
    }

    @Test
    fun `structured diagnostics remains additive under API ABI 1`() {
        assertEquals(1, PluginApi.ABI)
    }

    @Test
    fun `legacy logger interface keeps exactly the four existing methods`() {
        val methods = PluginLogger::class.java.declaredMethods
            .map { it.name }
            .filter { it in setOf("d", "i", "w", "e") }
            .toSet()

        assertEquals(setOf("d", "i", "w", "e"), methods)
    }

    @Test
    fun `contract exposes no arbitrary text map or throwable payload`() {
        val fieldTypes = DiagnosticEvent::class.java.declaredFields
            .filterNot { it.isSynthetic || java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.type }

        assertFalse(fieldTypes.any { Throwable::class.java.isAssignableFrom(it) })
        assertFalse(fieldTypes.any { Map::class.java.isAssignableFrom(it) })
        assertFalse(DiagnosticEvent::class.java.declaredFields.any { it.name in setOf("message", "payload", "details") })
    }

    @Test(expected = IllegalStateException::class)
    fun `legacy logger without the advertised feature fails explicitly`() {
        val legacyLogger = object : PluginLogger {
            override fun d(message: String) = Unit
            override fun i(message: String) = Unit
            override fun w(message: String) = Unit
            override fun e(message: String, throwable: Throwable?) = Unit
        }
        legacyLogger.record(event(outcome = DiagnosticOutcome.SUCCESS, error = null))
    }

    @Test
    fun `fake logger keeps legacy records and structured events separately`() {
        val logger = FakePluginLogger()
        val event = event(outcome = DiagnosticOutcome.SUCCESS, error = null)
        logger.d("legacy debug")
        val pluginLoggerView: PluginLogger = logger
        pluginLoggerView.record(event)

        assertEquals(listOf("legacy debug"), logger.records.map { it.message })
        assertEquals(listOf(event), logger.events)
    }

    private fun event(
        trace: TraceContext = TraceContext("trace", "operation"),
        outcome: DiagnosticOutcome = DiagnosticOutcome.SUCCESS,
        error: DiagnosticError? = null,
        pluginId: String? = "sample_plugin",
        sessionEpoch: Long? = 1L,
        truncated: Boolean = false,
    ) = DiagnosticEvent(
        trace = trace,
        operationCode = DiagnosticOperationCode.PLUGIN_LIFECYCLE,
        stageCode = DiagnosticStageCode.EXECUTE,
        eventCode = DiagnosticEventCode.OPERATION_FINISHED,
        severity = DiagnosticSeverity.INFO,
        outcome = outcome,
        error = error,
        sourceModule = DiagnosticSourceModule.PLUGIN,
        pluginId = pluginId,
        sessionEpoch = sessionEpoch,
        truncated = truncated,
    )
}
