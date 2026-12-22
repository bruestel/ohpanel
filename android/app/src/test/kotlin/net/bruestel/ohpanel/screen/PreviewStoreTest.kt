package net.bruestel.ohpanel.screen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What the web interface's kept pictures depend on (PreviewStore). */
class PreviewStoreTest {
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
    private val config = json("""{"version": 1, "display": {"background": "aurora", "language": "de", "home_after": 60, "screen": {"brightness": 60}},
        "home": {"relay_style": "neon", "relay_height": "low", "relays": [{"label": "Kitchen"}], "weather_icon": {"item": "W"}}, "pages": []}""")

    @Test fun aLookOnlyByWhatItShows() {
        val a = PreviewStore.sample(config, "glass")
        assertTrue("Licht" in a.toString() && "Radio" in a.toString() && "Kitchen" !in a.toString())
        // the names, the pages, the look chosen now: the same picture
        assertEquals(a, PreviewStore.sample(json(config.toString().replace("Kitchen", "Bath").replace("neon", "ring").replace("60", "30")), "glass"))
        for ((from, to) in listOf("aurora" to "dunes", "\"low\"" to "\"high\"", "\"de\"" to "\"fr\""))
            assertNotEquals(a, PreviewStore.sample(json(config.toString().replace(from, to)), "glass"))
    }

    @Test fun exampleNamesInEveryLanguage() {
        val texts = json(File("../../shared/texts/texts.json").readText())
        val codes = (texts["languages"] as kotlinx.serialization.json.JsonArray).map { Format.str(it.jsonObject, "code") }
        assertEquals(codes.toSet(), PreviewStore.NAMES.keys)
    }

    @Test fun drawnWithTheSavedOne() {
        assertTrue(PreviewStore.drawsAlike(config, json(config.toString().replace("\"brightness\":60", "\"brightness\":85"))))
        assertFalse(PreviewStore.drawsAlike(config, json(config.toString().replace("Kitchen", "Bath"))))
    }
}
