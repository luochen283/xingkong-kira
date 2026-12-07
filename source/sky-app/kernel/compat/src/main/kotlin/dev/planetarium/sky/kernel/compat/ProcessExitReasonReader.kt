package dev.planetarium.sky.kernel.compat

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import kotlinx.serialization.Serializable

@Serializable
enum class ExitClassification {
    BENIGN_USER_OR_SYSTEM,
    ABNORMAL_CRASH_OR_ANR,
    OTHER_OR_UNKNOWN,
}

@Serializable
data class HistoricalExitSummary(
    val timestampEpochMs: Long,
    val pid: Int,
    val reasonCode: Int,
    val reasonLabel: String,
    val status: Int,
    val classification: ExitClassification,
    val description: String,
)

/**
 * PLAN.md Section 6.3 & Section 9.2 — Unified API 30+ `ApplicationExitInfo` reader in `:kernel:compat`.
 *
 * Distinguishes benign exits (user swipe-away, `am force-stop`, LMK `REASON_LOW_MEMORY`) from real
 * Java/native crashes or ANRs, and degrades cleanly to an empty list on Android 9–10 (API 28–29).
 */
object ProcessExitReasonReader {

    fun readRecentExits(context: Context, maxNum: Int = 5): List<HistoricalExitSummary> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return emptyList()
        }
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return emptyList()
            val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, maxNum)
            exits.map { info ->
                val code = info.reason
                HistoricalExitSummary(
                    timestampEpochMs = info.timestamp,
                    pid = info.pid,
                    reasonCode = code,
                    reasonLabel = reasonName(code),
                    status = info.status,
                    classification = classifyReason(code),
                    description = (info.description ?: "").take(160),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun classifyReason(reasonCode: Int): ExitClassification {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ExitClassification.OTHER_OR_UNKNOWN
        }
        return when (reasonCode) {
            ApplicationExitInfo.REASON_USER_REQUESTED,
            ApplicationExitInfo.REASON_USER_STOPPED,
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_UPDATED,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> ExitClassification.BENIGN_USER_OR_SYSTEM

            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> ExitClassification.ABNORMAL_CRASH_OR_ANR

            else -> ExitClassification.OTHER_OR_UNKNOWN
        }
    }

    fun reasonName(reasonCode: Int): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "API_BELOW_30($reasonCode)"
        return when (reasonCode) {
            ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
            ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
            ApplicationExitInfo.REASON_CRASH -> "CRASH"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
            ApplicationExitInfo.REASON_ANR -> "ANR"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
            ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
            else -> "OTHER($reasonCode)"
        }
    }
}
