package dev.planetarium.sky.pluginapi

/**
 * Submit a closed-schema event to a host advertising `structured-diagnostics-v1`.
 * Manifest schema 2 is the load-time gate for packages that call this extension.
 */
fun PluginLogger.record(event: DiagnosticEvent) {
    val structured = this as? StructuredDiagnosticLogger
        ?: error("Host does not provide structured-diagnostics-v1")
    structured.record(event)
}

/**
 * Opaque correlation identifiers created by the host and explicitly passed through an operation.
 * Values are deliberately restricted to URL-safe ASCII so they remain safe in bounded diagnostics.
 */
data class TraceContext(
    val traceId: String,
    val operationId: String,
    val parentOperationId: String? = null,
) {
    init {
        requireIdentifier(traceId, "traceId")
        requireIdentifier(operationId, "operationId")
        parentOperationId?.let { requireIdentifier(it, "parentOperationId") }
        require(parentOperationId != operationId) { "parentOperationId must not equal operationId" }
    }

    companion object {
        const val MAX_ID_LENGTH: Int = 64
        private val ID_PATTERN = Regex("^[A-Za-z0-9_-]{1,$MAX_ID_LENGTH}$")

        private fun requireIdentifier(value: String, name: String) {
            require(ID_PATTERN.matches(value)) {
                "$name must contain 1..$MAX_ID_LENGTH URL-safe ASCII characters"
            }
        }
    }
}

enum class DiagnosticOutcome {
    SUCCESS,
    FAILURE,
    CANCELLED,
    PARTIAL,
}

enum class DiagnosticSeverity {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

enum class DiagnosticOperationCode {
    APP_STARTUP,
    PLUGIN_LIFECYCLE,
    EXTERNAL_PLUGIN,
    DOCUMENT,
    STORAGE,
    PERMISSION,
    SCHEDULER,
    NOTIFICATION,
    MEDIA,
    PIPELINE,
    VOCABULARY,
    DIAGNOSTICS,
}

enum class DiagnosticStageCode {
    START,
    VALIDATE,
    LOAD,
    AUTHORIZE,
    EXECUTE,
    COMMIT,
    CLEANUP,
    COMPLETE,
}

enum class DiagnosticEventCode {
    OPERATION_STARTED,
    STAGE_COMPLETED,
    OPERATION_FINISHED,
    ERROR_REPORTED,
    STATE_CHANGED,
    RETRY_SCHEDULED,
}

enum class DiagnosticErrorCode {
    PERMISSION_DENIED,
    UNSUPPORTED_FORMAT,
    INTEGRITY_FAILURE,
    QUOTA_EXCEEDED,
    IO_FAILURE,
    MIGRATION_FAILURE,
    BUSY,
    UNAVAILABLE,
    CONFLICT,
    TIMEOUT,
    INTERNAL,
}

enum class DiagnosticRecoveryAction {
    NONE,
    RETRY,
    GRANT_PERMISSION,
    FREE_STORAGE,
    SELECT_SUPPORTED_INPUT,
    REVIEW_SETTINGS,
    RESTORE_BACKUP,
    CONTACT_SUPPORT,
}

enum class DiagnosticSourceModule {
    APP,
    KERNEL,
    PLUGIN_LOADER,
    CAPABILITY,
    PLUGIN,
}

/** Stable, non-localized failure identity. UI maps this code to a user-readable message. */
data class DiagnosticError(
    val code: DiagnosticErrorCode,
    val retryable: Boolean,
    val recoveryAction: DiagnosticRecoveryAction,
)

/**
 * Closed-schema event contract. It intentionally has no message, arbitrary map, Throwable,
 * path, URI, document content, or other user-controlled payload. Wall-clock timestamp and
 * monotonic stage duration are host-owned envelope fields, never plugin-supplied values.
 */
data class DiagnosticEvent(
    val trace: TraceContext,
    val operationCode: DiagnosticOperationCode,
    val stageCode: DiagnosticStageCode,
    val eventCode: DiagnosticEventCode,
    val severity: DiagnosticSeverity,
    val outcome: DiagnosticOutcome,
    val error: DiagnosticError? = null,
    val sourceModule: DiagnosticSourceModule,
    val pluginId: String? = null,
    val sessionEpoch: Long? = null,
    /** Set by a bounded encoder when it has to omit optional representation data. */
    val truncated: Boolean = false,
) {
    init {
        require((outcome == DiagnosticOutcome.FAILURE || outcome == DiagnosticOutcome.PARTIAL) == (error != null)) {
            "FAILURE/PARTIAL events require an error code; SUCCESS/CANCELLED events must not carry one"
        }
        pluginId?.let {
            require(PLUGIN_ID_PATTERN.matches(it)) { "pluginId must be a valid stable plugin identifier" }
        }
        require(sessionEpoch == null || sessionEpoch >= 0L) { "sessionEpoch must be non-negative" }
    }

    /** Stable bounded wire-like representation for compatibility sinks and contract tests. */
    fun toCanonicalLine(): String = buildString {
        append("d1")
        append("|trace=").append(trace.traceId)
        append("|operation=").append(trace.operationId)
        trace.parentOperationId?.let { append("|parent=").append(it) }
        append("|operationCode=").append(operationCode.name)
        append("|stage=").append(stageCode.name)
        append("|eventCode=").append(eventCode.name)
        append("|severity=").append(severity.name)
        append("|outcome=").append(outcome.name)
        append("|source=").append(sourceModule.name)
        pluginId?.let { append("|plugin=").append(it) }
        sessionEpoch?.let { append("|epoch=").append(it) }
        error?.let {
            append("|error=").append(it.code.name)
            append("|retryable=").append(it.retryable)
            append("|recovery=").append(it.recoveryAction.name)
        }
        if (truncated) append("|truncated=true")
    }.also { require(it.length <= MAX_ENCODED_CHARS) { "canonical diagnostic event exceeded its fixed limit" } }

    companion object {
        const val MAX_ENCODED_CHARS: Int = 512
        private val PLUGIN_ID_PATTERN = Regex("^[a-z0-9][a-z0-9_-]{1,31}$")
    }
}
