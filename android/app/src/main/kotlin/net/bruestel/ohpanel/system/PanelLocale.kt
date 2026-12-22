package net.bruestel.ohpanel.system

import net.bruestel.ohpanel.device.nspanelpro.EwelinkConfig
import android.content.Context
import android.content.res.Configuration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/**
 * The panel's language as its user sees it: the eWeLink app's own setting (Settings → Language there; it does not
 * change Android's, which stays en-US), `LOCAL_SETTING_LANGUAGE_INFO` in its settings file, e.g.
 * {"tag": "de-DE", "showWords": "Deutsch", ...}. Without the eWeLink app, Android's.
 */
object PanelLocale {
    private const val KEY = "LOCAL_SETTING_LANGUAGE_INFO"

    /** Reads a file as root: not on the main thread. */
    fun locale(): Locale = ewelink() ?: Locale.getDefault()

    /**
     * The eWeLink app's language; Android's without the eWeLink app or without a language chosen there; null when
     * its settings cannot be read now (root not ready early at boot): no answer to keep.
     */
    fun ewelink(): Locale? {
        val xml = EwelinkConfig.read()
            ?: return if (EwelinkConfig.present() == false) Locale.getDefault() else null
        val tag = EwelinkConfig.string(xml, KEY)?.let { info ->
            runCatching { Json.parseToJsonElement(info).jsonObject["tag"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        }
        return tag?.takeIf { it.isNotBlank() }?.let { Locale.forLanguageTag(it) } ?: Locale.getDefault()
    }

    /** `context` with its resources in `locale` (values-de, ...; English where there is none). */
    fun context(context: Context, locale: Locale): Context =
        context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) })
}
