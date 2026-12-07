package dev.planetarium.sky

import dev.planetarium.sky.kernel.SkyKernelBootstrap
import leakcanary.AppWatcher

object DebugLeakWatcherInstaller {
    fun install() {
        SkyKernelBootstrap.debugLeakWatcher = { target, description ->
            if (AppWatcher.isInstalled) {
                AppWatcher.objectWatcher.expectWeaklyReachable(target, description)
            }
        }
    }
}
