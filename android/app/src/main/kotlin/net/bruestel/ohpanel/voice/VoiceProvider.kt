package net.bruestel.ohpanel.voice

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.json.JSONObject

/**
 * Who answers what is said at the panel: the voice assistant's provider, chosen under Settings → Voice. The panel
 * listens (its microphone, the end of a sentence by its silence) and plays the answer; the provider makes the answer
 * of what was said -- speech recognition, the model, openHAB, speech -- in its own way.
 *
 * One so far: [OhpanelVoice], one's own voice server. Another (a cloud's, Home Assistant's, ...) comes as one more
 * implementation, in [VoiceProvider.ALL], with its own settings on the web page.
 */
interface VoiceProvider {
    /** stored as the config's "provider" (and in a backup): never changed once out */
    val id: String
    /** shown on the web page */
    val title: String

    /** Why [cfg] would not do for this provider (an address missing, ...), or null. */
    fun problem(cfg: VoiceAssistant.Config): String?

    /** {ok, ...} as the provider tells (for the web page), or {ok: false, error}. */
    fun health(cfg: VoiceAssistant.Config): JsonObject

    /**
     * The answer to what was said (16 kHz mono 16 bit WAV), as the panel's [panel] asks; [heard]: what was understood,
     * told before the answer where the provider can (else not at all).
     */
    fun ask(cfg: VoiceAssistant.Config, panel: String, wav: ByteArray, heard: (String) -> Unit = {}): Answer

    /** [text] spoken in [voice] / [speaker] (empty: the provider's own): its speech and the voice used. */
    fun speak(cfg: VoiceAssistant.Config, text: String, voice: String, speaker: String, neutral: Boolean = false): Pair<Speech, String>

    /** Before a sentence goes: the connection made ready (a handshake out of the way); nothing by default. */
    fun warm(cfg: VoiceAssistant.Config) {}

    /**
     * An answer: what was understood, the reply, its speech (none: the reply is shown only), whether the reply asks
     * back (the panel listens again when it has been spoken), and the whole answer as the provider gave it (without
     * the speech), for the web page. Given as soon as the reply is known: its speech may still be coming.
     */
    class Answer(val transcript: String, val reply: String, val speech: Speech?, val expectReply: Boolean,
                 val details: JSONObject, val language: String = "", val persona: String = "")

    /**
     * Speech as it comes: 16 bit mono PCM at [rate], piece by piece ([next] blocks until the next is there; null:
     * no more, also when the connection broke -- what came is played). Closed when played or no longer wanted.
     */
    interface Speech : java.io.Closeable {
        val rate: Int
        fun next(): ShortArray?
        override fun close() {}

        companion object {
            /** Speech that came whole. */
            fun of(pcm: ShortArray, rate: Int): Speech = object : Speech {
                override val rate = rate
                private var given = false
                override fun next(): ShortArray? = if (given) null else { given = true; pcm }
            }
        }
    }

    companion object {
        val ALL: List<VoiceProvider> = listOf(OhpanelVoice)

        fun of(id: String): VoiceProvider? = ALL.firstOrNull { it.id == id }
    }
}
