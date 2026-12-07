package dev.planetarium.sky

import android.app.Application
import android.content.ComponentCallbacks2
import dev.planetarium.sky.generated.PluginIndex
import dev.planetarium.sky.kernel.SkyKernelBootstrap
import dev.planetarium.sky.kernel.SkyStartupCrashShield

class SkyApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        // Install sanitized cold-start crash shield BEFORE any subsystem initialization
        SkyStartupCrashShield.install(this)
        SkyKernelBootstrap.launcherActivityClass = MainActivity::class.java
        if (!packageName.endsWith(".m1test")) DebugLeakWatcherInstaller.install()

        // NOTE (Confirmed perf fix `slow_whole_doc_draw_fix`):
        // Global `WebView.enableSlowWholeDocumentDraw()` was removed so the 90/120Hz shell WebView
        // preserves full Chromium tile culling and GPU partial-damage rasterization on mobile devices.

        // Cold-start M5 microkernel + single-pass Keystore canary verification
        SkyKernelBootstrap.initializeWithContext(
            context = this,
            entries = PluginIndex.entries + DebugPluginEntries.entries(packageName) + externalPluginEntries(this),
            forceSafeMode = false,
        )
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        SkyKernelBootstrap.onTrimMemory(level)
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        SkyKernelBootstrap.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
    }
}
