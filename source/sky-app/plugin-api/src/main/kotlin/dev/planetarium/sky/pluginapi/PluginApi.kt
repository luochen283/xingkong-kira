package dev.planetarium.sky.pluginapi

/**
 * Host plugin-api ABI constants.
 *
 * External `.skypkg` packages declare the ABI they were compiled against in their
 * `manifest.json` (`apiVersion`). The host refuses to load a package whose `apiVersion`
 * does not exactly match [ABI]; such packages must be recompiled against a matching host.
 *
 * ABI is bumped only when the plugin-api surface changes in a binary-incompatible way
 * (signature removal, behavioral contract change). Additive changes do not bump it.
 */
object PluginApi {
    const val ABI: Int = 1
}
