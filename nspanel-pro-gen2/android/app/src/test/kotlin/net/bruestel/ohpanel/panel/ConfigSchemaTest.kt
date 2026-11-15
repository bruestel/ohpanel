package net.bruestel.ohpanel.panel

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The cases the ESP32 and the NSPanel Pro share (test/config/cases.json; the ESP32's test/host/schema_test.cpp runs
 * them through Schema.cpp): each valid one taken, each other refused with an issue at its path or below it.
 */
class ConfigSchemaTest {
    /** the repository's root: the tests run in nspanel-pro-gen2/android/app */
    private val root = File("../../..").canonicalFile
    private val schema = ConfigSchema(File(root, "docs/panel-config.schema.json").readText())

    private fun under(path: String, at: String) = path == at || path.startsWith("$at.") || path.startsWith("$at[")

    @Test fun sharedCases() {
        val cases = Json.parseToJsonElement(File(root, "test/config/cases.json").readText()) as JsonArray
        val failures = mutableListOf<String>()
        for (c in cases) {
            c as JsonObject
            val name = (c["name"] as JsonPrimitive).content
            val config = (c["file"] as? JsonPrimitive)?.contentOrNull?.let { Json.parseToJsonElement(File(root, it).readText()) }
                ?: c["config"]!!
            val issues = schema.validate(config)
            val valid = (c["valid"] as? JsonPrimitive)?.booleanOrNull == true
            val at = (c["issue"] as? JsonPrimitive)?.contentOrNull
            if (valid && issues.isNotEmpty()) failures += "$name: expected valid, got $issues"
            if (at != null && issues.none { under(it.path, at) }) failures += "$name: expected an issue at \"$at\", got $issues"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun pathsAsTheEsp32Writes() {
        assertEquals("pages[0].buttons[2].open", ConfigSchema.path("/pages/0/buttons/2/open"))
        assertEquals("", ConfigSchema.path(""))
        assertEquals("version", ConfigSchema.path("/version"))
    }
}
