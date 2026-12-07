package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.AssetRef
import dev.planetarium.sky.pluginapi.AssetService
import dev.planetarium.sky.pluginapi.BundledAsset
import dev.planetarium.sky.pluginapi.EventBus
import dev.planetarium.sky.pluginapi.PluginEvent
import dev.planetarium.sky.pluginapi.PluginStorage
import dev.planetarium.sky.pluginapi.RawAssetReader
import dev.planetarium.sky.pluginapi.SysAsset
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import java.io.Closeable
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KClass

data class PluginResourceSnapshot(
    val pluginId: String,
    val hasActiveScope: Boolean,
    val activeChildCoroutines: Int,
    val activeEventSubscriptions: Int,
    val openFileHandles: Int,
    val forceClosedLeakedHandles: Int,
    val deactivationCount: Int,
    val lastMemoryTrimLevel: Int,
)

/**
 * PLAN.md Section 8 & Section 11 (M5) — Per-Plugin Resource Ledger.
 *
 * Tracks coroutines, event-bus subscriptions, and open stream/file handles created via
 * `PluginContext`. When a plugin deactivates, every tracked resource under its ID is cancelled
 * or closed so zero subscriptions, streams, or references leak across lifecycle boundaries.
 */
class PluginResourceLedger(
    private val logSink: (level: String, tag: String, message: String) -> Unit = { _, _, _ -> },
) {
    private class LedgerBucket {
        @Volatile
        var supervisorJob: Job? = null
        val subscriptionJobs: MutableSet<Job> = ConcurrentHashMap.newKeySet()
        val openStreams: MutableSet<Closeable> = ConcurrentHashMap.newKeySet()
        val forceClosedCount = AtomicInteger(0)
        val deactivationCount = AtomicInteger(0)
    }

    private val buckets = ConcurrentHashMap<String, LedgerBucket>()
    private val lastTrimLevel = AtomicInteger(0)

    private fun bucket(pluginId: String): LedgerBucket =
        buckets.computeIfAbsent(pluginId) { LedgerBucket() }

    fun attachSupervisorJob(pluginId: String, supervisorJob: Job) {
        bucket(pluginId).supervisorJob = supervisorJob
    }

    fun recordTrimMemory(level: Int) {
        lastTrimLevel.set(level)
    }

    val currentTrimLevel: Int
        get() = lastTrimLevel.get()

    fun snapshotFor(pluginId: String): PluginResourceSnapshot {
        val b = buckets[pluginId]
        val sup = b?.supervisorJob
        val activeChildren = sup?.children?.count { it.isActive } ?: 0
        val liveSubs = b?.subscriptionJobs?.count { it.isActive } ?: 0
        return PluginResourceSnapshot(
            pluginId = pluginId,
            hasActiveScope = sup?.isActive == true,
            activeChildCoroutines = activeChildren,
            activeEventSubscriptions = liveSubs,
            openFileHandles = b?.openStreams?.size ?: 0,
            forceClosedLeakedHandles = b?.forceClosedCount?.get() ?: 0,
            deactivationCount = b?.deactivationCount?.get() ?: 0,
            lastMemoryTrimLevel = lastTrimLevel.get(),
        )
    }

    fun wrapEventBus(pluginId: String, delegate: EventBus): EventBus = object : EventBus {
        override fun publish(event: PluginEvent) = delegate.publish(event)

        override fun <E : PluginEvent> observe(eventType: KClass<E>): Flow<E> =
            trackSubscriptionFlow(pluginId, delegate.observe(eventType))

        override fun observeTopic(topic: String): Flow<PluginEvent> =
            trackSubscriptionFlow(pluginId, delegate.observeTopic(topic))
    }

    private fun <T> trackSubscriptionFlow(pluginId: String, upstream: Flow<T>): Flow<T> = flow {
        val collectorJob = currentCoroutineContext().job
        val b = bucket(pluginId)
        b.subscriptionJobs += collectorJob
        try {
            upstream.collect { emit(it) }
        } finally {
            b.subscriptionJobs -= collectorJob
        }
    }

    fun wrapStorage(pluginId: String, delegate: PluginStorage): PluginStorage = object : PluginStorage {
        override suspend fun writeAtomic(relativePath: String, bytes: ByteArray, inCache: Boolean) =
            delegate.writeAtomic(relativePath, bytes, inCache)

        override suspend fun readBytes(relativePath: String, inCache: Boolean): ByteArray? =
            delegate.readBytes(relativePath, inCache)

        override suspend fun writeStreamAtomic(
            relativePath: String,
            inCache: Boolean,
            writer: (OutputStream) -> Unit,
        ) {
            delegate.writeStreamAtomic(relativePath, inCache) { rawOut ->
                val tracked = trackOutputStream(pluginId, rawOut)
                try {
                    writer(tracked)
                } finally {
                    bucket(pluginId).openStreams -= tracked
                }
            }
        }

        override suspend fun openReadStream(relativePath: String, inCache: Boolean): InputStream? =
            delegate.openReadStream(relativePath, inCache)?.let { trackInputStream(pluginId, it) }

        override suspend fun delete(relativePath: String, inCache: Boolean): Boolean =
            delegate.delete(relativePath, inCache)

        override suspend fun listFiles(prefix: String, inCache: Boolean): List<String> =
            delegate.listFiles(prefix, inCache)
    }

    fun wrapAssetService(pluginId: String, delegate: AssetService): AssetService = object : AssetService {
        override fun sys(key: SysAsset): AssetRef = delegate.sys(key)
        override fun bundled(key: BundledAsset): AssetRef = delegate.bundled(key)
        override fun openRaw(key: BundledAsset.Raw): InputStream =
            trackInputStream(pluginId, delegate.openRaw(key))
    }

    fun wrapRawAssetReader(pluginId: String, delegate: RawAssetReader): RawAssetReader = object : RawAssetReader {
        override fun openRaw(key: String): InputStream =
            trackInputStream(pluginId, delegate.openRaw(key))
    }

    fun trackInputStream(pluginId: String, raw: InputStream): InputStream {
        val b = bucket(pluginId)
        val closed = AtomicBoolean(false)
        lateinit var wrapper: FilterInputStream
        wrapper = object : FilterInputStream(raw) {
            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    b.openStreams -= wrapper
                    super.close()
                }
            }
        }
        b.openStreams += wrapper
        return wrapper
    }

    private fun trackOutputStream(pluginId: String, raw: OutputStream): OutputStream {
        val b = bucket(pluginId)
        val closed = AtomicBoolean(false)
        lateinit var wrapper: FilterOutputStream
        wrapper = object : FilterOutputStream(raw) {
            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    b.openStreams -= wrapper
                    super.close()
                }
            }
        }
        b.openStreams += wrapper
        return wrapper
    }

    /**
     * Releases all coroutines, event subscriptions, and open file handles owned by [pluginId].
     */
    fun releaseAllForPlugin(pluginId: String) {
        val b = buckets[pluginId] ?: return
        b.deactivationCount.incrementAndGet()

        val subs = b.subscriptionJobs.toList()
        b.subscriptionJobs.clear()
        for (job in subs) {
            job.cancel()
        }

        b.supervisorJob?.cancel()
        b.supervisorJob = null

        val leakedStreams = b.openStreams.toList()
        b.openStreams.clear()
        if (leakedStreams.isNotEmpty()) {
            b.forceClosedCount.addAndGet(leakedStreams.size)
            for (c in leakedStreams) {
                runCatching { c.close() }
            }
            logSink(
                "WARN",
                "Kernel.ResourceLedger",
                "Force-closed ${leakedStreams.size} unclosed stream handle(s) on deactivate of '$pluginId'.",
            )
        }
    }
}
