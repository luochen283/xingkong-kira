package dev.planetarium.sky.pluginapi

import java.io.InputStream

/**
 * PLAN.md Section 2 ("未完工登记表") — Reserved & Provisional Contracts (`D-01`..`D-06`).
 *
 * Every entry in Section 2 is bidirectionally verified by `DeferredRegistryTest` and
 * reported by `./gradlew deferredReport`.
 */
object SkyPluginContractVersion {
    const val BASE_PACKAGE: String = "dev.planetarium.sky"

    @Deferred("D-03")
    const val CONTRACT_SCHEMA_VERSION: Int = 1
}

@Deferred("D-01")
interface PluginHttp {
    @Deferred("D-01")
    fun ensureAvailable(): Nothing = throw DeferredFeatureException("D-01")
}

@Deferred("D-02")
interface AppUpdateChecker {
    @Deferred("D-02")
    fun ensureManualUpdateOnly(): Nothing = throw DeferredFeatureException("D-02")
}

@Deferred("D-05")
interface RawAssetReader {
    @Deferred("D-05")
    fun openRaw(key: String): InputStream
}

@Deferred("D-06")
interface ForegroundTask {
    @Deferred("D-06")
    fun ensureAvailable(): Nothing = throw DeferredFeatureException("D-06")
}
