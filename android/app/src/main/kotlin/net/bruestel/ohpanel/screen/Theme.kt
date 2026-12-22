package net.bruestel.ohpanel.screen

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * A background's colours, as the display design has them (esp32/boards/nspanel/nextion/display-manifest-eu.json,
 * "backgrounds": generate.py's THEMES and what goes with them), with the configuration's display.theme over them.
 * Colours as ARGB.
 *
 * tile, tileText, tileDim: a tile that is off, its text, its icon; tileOn, tileOnText: one that is on. state, stateOn:
 * a button's state line. track, trackOn: a bar's empty part. ring: an active tile ringed in the accent (White).
 */
data class Theme(
    val id: String,
    val accent: Int, val text: Int, val dim: Int,
    val tile: Int, val tileText: Int, val tileDim: Int, val tileOn: Int, val tileOnText: Int,
    val pill: Int, val track: Int, val trackOn: Int, val state: Int, val stateOn: Int,
    val ring: Boolean = false, val light: Boolean = false,
    val palette: Map<String, Int> = emptyMap(),
    /** the weather pictures: "fill", or "line-strong" (White) */
    val weather: String = "fill",
) {
    companion object {
        /** the ESP32's palette (Format.cpp kPalette, RGB565) */
        private val PALETTE565 = mapOf(
            "white" to 65535, "black" to 0, "red" to 63488, "green" to 21920, "blue" to 1055,
            "yellow" to 65472, "brown" to 33280, "grey" to 33808, "light-grey" to 52857, "dark-grey" to 10597,
        )

        fun rgb565(v: Int): Int {
            val r = (v shr 11 and 31) * 255 / 31; val g = (v shr 5 and 63) * 255 / 63; val b = (v and 31) * 255 / 31
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val PALETTE: Map<String, Int> = PALETTE565.mapValues { rgb565(it.value) }

        fun hex(s: String?): Int? {
            if (s == null || s.length != 7 || s[0] != '#') return null
            return s.substring(1).toIntOrNull(16)?.let { (0xFF shl 24) or it }
        }

        /** A background's theme from the manifest's entry ({"id", "theme": {...}}). */
        fun of(id: String, t: JsonObject): Theme {
            fun c(k: String, d: String = "#ffffff") = hex(Format.str(t, k, d)) ?: hex(d)!!
            return Theme(
                id, c("accent", "#4fc3f7"), c("text"), c("dim", "#c8ccc8"),
                c("tile", "#2c2c2c"), c("tile_text"), c("tile_dim", "#c8ccc8"), c("tile_on"), c("tile_on_text", "#2c2c2c"),
                c("pill", "#3c423c"), c("track", "#4a4a4a"), c("track_on", "#d9d9d9"), c("state", "#9a9a9a"), c("state_on", "#6b6b6b"),
                ring = (t["ring"] as? JsonPrimitive)?.booleanOrNull == true,
                light = (t["light"] as? JsonPrimitive)?.booleanOrNull == true,
                palette = (t["palette"] as? JsonObject)?.mapNotNull { (k, v) -> hex((v as? JsonPrimitive)?.content)?.let { k to it } }?.toMap().orEmpty(),
                weather = Format.str(t, "weather", "fill"),
            )
        }

        val AURORA = Theme("aurora", hex("#4fc3f7")!!, hex("#ffffff")!!, hex("#c8ccc8")!!, hex("#2c2c2c")!!, hex("#ffffff")!!,
            hex("#c8ccc8")!!, hex("#ffffff")!!, hex("#2c2c2c")!!, hex("#3c423c")!!, hex("#4a4a4a")!!, hex("#d9d9d9")!!,
            hex("#9a9a9a")!!, hex("#6b6b6b")!!)
    }

    /** display.theme's accent, text, dim over the background's (each left out: the background's). */
    fun with(display: JsonObject?): Theme {
        val t = Format.obj(display, "theme") ?: return this
        // a colour of the theme names the background's own (theme-* is not taken in display.theme itself)
        fun pick(k: String, own: Int) = Format.str(t, k).let { n -> PALETTE_OF(n) ?: hex(n) } ?: own
        return copy(accent = pick("accent", accent), text = pick("text", text), dim = pick("dim", dim))
    }

    private fun PALETTE_OF(name: String): Int? = palette[name] ?: PALETTE[name]

    /** A colour of the configuration: a palette name, theme-accent / -text / -dim, #rrggbb; null if none. */
    fun color(name: String?): Int? = when (name) {
        null, "" -> null
        "theme-accent" -> accent
        "theme-text" -> text
        "theme-dim" -> dim
        else -> PALETTE_OF(name) ?: hex(name)
    }

    /** An active tile's icon: the accent, on a ringed (White) background the tile's text (Engine::lit_icon). */
    fun litIcon(colour: Int) = if (ring) tileOnText else colour
}
