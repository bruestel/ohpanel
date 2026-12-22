package net.bruestel.ohpanel.panel

import io.github.optimumcode.json.schema.JsonSchema
import io.github.optimumcode.json.schema.ValidationError
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * The panel configuration checked as the ESP32 checks it: against docs/panel-config.schema.json -- the schema both
 * follow, the ESP32's esp32/components/panel/src/Schema.cpp written to it -- and what a schema cannot say ([ConfigChecks]).
 * Each issue with its place as the ESP32 writes it ("pages[0].buttons[2].open") and what is wrong. Free of Android
 * so it can be tested on the host against the cases both share (shared/test/cases.json).
 */
class ConfigSchema(schemaText: String) {
    data class Issue(val path: String, val message: String) {
        override fun toString() = if (path.isEmpty()) message else "$path: $message"
    }

    companion object {
        /** as the ESP32's: no more than this many issues reported */
        const val MAX_ISSUES = 25

        /** "/pages/0/buttons/2/open" as the ESP32 writes it: "pages[0].buttons[2].open" */
        fun path(pointer: String): String {
            val out = StringBuilder()
            for (raw in pointer.split('/').drop(1)) {
                val part = raw.replace("~1", "/").replace("~0", "~")
                if (part.isNotEmpty() && part.all { it.isDigit() }) out.append('[').append(part).append(']')
                else { if (out.isNotEmpty()) out.append('.'); out.append(part) }
            }
            return out.toString()
        }
    }

    private val schema = JsonSchema.fromDefinition(schemaText)

    /** What is wrong with `config`; empty when it is as the panel takes it. */
    fun validate(config: JsonElement): List<Issue> {
        if (config !is JsonObject) return listOf(Issue("", "the configuration must be a JSON object"))
        val errors = mutableListOf<ValidationError>()
        schema.validate(config, errors::add)
        // one issue a place: an "anyOf" (a number or {"value", "item"}) tells why each of its forms is not it
        val issues = errors.map { issue(it) }.distinctBy { it.path }.toMutableList()
        // the rest is read against the rules of the version only
        if (issues.none { it.path == "version" }) issues += ConfigChecks(config).run()
        return issues.distinct().take(MAX_ISSUES)
    }

    /** The library's words where the ESP32 has its own. */
    private fun issue(e: ValidationError): Issue {
        val at = path(e.objectPath.toString())
        val keyword = e.schemaPath.toString().substringAfterLast('/')
        val inner = e.schemaPath.toString()
        val message = when {
            inner.endsWith("/additionalProperties") || inner.endsWith("/unevaluatedProperties") -> "unknown member"
            e.message.contains("false schema") -> "is not allowed here"
            // as the ESP32: at the member that is missing ("pages[0].title: is required")
            keyword == "required" || e.message.startsWith("missing required properties") -> {
                val names = Regex("\\[(.*)]").find(e.message)?.groupValues?.get(1)?.split(',')?.map { it.trim() }.orEmpty()
                if (names.size == 1) return Issue(if (at.isEmpty()) names[0] else "$at.${names[0]}", "is required")
                e.message.replace("missing required properties: ", "needs ")
            }
            else -> e.message
        }
        return Issue(at, message)
    }
}
