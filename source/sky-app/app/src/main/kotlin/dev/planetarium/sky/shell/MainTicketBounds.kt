package dev.planetarium.sky.shell

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive

/** The visible slot intersection as fractions of the WebView viewport, never raw device pixels. */
internal data class MainTicketBounds(val left: Float, val top: Float, val right: Float, val bottom: Float)

internal fun parseMainTicketBounds(message: JsonObject): MainTicketBounds? = runCatching {
    if (message["visible"]?.jsonPrimitive?.booleanOrNull != true) return null
    val coordinates = listOf("left", "top", "right", "bottom").map { key ->
        message[key]?.jsonPrimitive?.doubleOrNull ?: return null
    }
    if (coordinates.any { !it.isFinite() || it < 0.0 || it > 1.0 }) return null
    val (l, t, r, b) = coordinates
    if (r <= l || b <= t) return null
    MainTicketBounds(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())
}.getOrNull()
