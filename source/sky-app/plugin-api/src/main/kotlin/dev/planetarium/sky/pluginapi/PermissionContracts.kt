package dev.planetarium.sky.pluginapi

import kotlinx.coroutines.flow.Flow

/**
 * PLAN.md Section 5.3 — Four mandatory authorization states returned by [PermissionGate].
 * Plugins MUST handle all four states explicitly:
 * - [GRANTED]: Full runtime grant + active plugin grant record.
 * - [PARTIAL]: Android 14+ (`READ_MEDIA_VISUAL_USER_SELECTED`) "Select photos/videos" partial access.
 * - [DENIED]: User declined (or revoked per-plugin in app Settings), can request again with rationale.
 * - [PERMANENTLY_DENIED]: System blocked further prompts ("Don't ask again") or undeclared in manifest;
 *   user must open system App Info settings if declared.
 */
enum class PermissionGrantState {
    GRANTED,
    PARTIAL,
    DENIED,
    PERMANENTLY_DENIED,
}

/**
 * PLAN.md Section 5.3 — Kernel-enforced Runtime Permission Gateway.
 *
 * Verifies three conditions before showing any OS permission dialog:
 * 1. [permission] is statically declared in this plugin's `kernelPlugin { permissions(...) }`.
 * 2. Per-plugin authorization ledger in app Settings has not been explicitly locked/revoked without prompt.
 * 3. Current Android OS grant state (including API 34+ partial media selection).
 */
interface PermissionGate {
    suspend fun status(permission: Permission): PermissionGrantState
    suspend fun request(permission: Permission): PermissionGrantState
    fun observeStatuses(): Flow<Map<Permission, PermissionGrantState>>
}
