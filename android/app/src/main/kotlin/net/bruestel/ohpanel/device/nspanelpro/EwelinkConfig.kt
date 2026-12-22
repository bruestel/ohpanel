package net.bruestel.ohpanel.device.nspanelpro

import net.bruestel.ohpanel.system.Root
import android.content.Context
import android.util.Log
import java.io.File

/**
 * The eWeLink app's plain_config.xml (SharedPreferences, unencrypted): its Home App and its web
 * interface's password live there. Read and written as root in init's mount namespace (an app's
 * own namespace shows only its own data, Root.runGlobal).
 *
 * eWeLink keeps the file in memory and writes it back whole, so a change stops it first and starts it
 * again after: it then reads the new values (its Zigbee, Matter and relay rules pause for those
 * seconds; and unless "rooted" it switches network ADB off as it starts -- AdbControl.keepOn).
 */
object EwelinkConfig {
    private const val TAG = "OHpanel.Ewelink"
    const val PACKAGE = "com.eWeLinkControlPanel"
    private const val MAIN = "$PACKAGE/com.coolkit.nspanelpro.ui.activity.MainActivity"
    private const val FILE = "/data/data/$PACKAGE/shared_prefs/plain_config.xml"

    /**
     * Whether the eWeLink app's settings are there: true, false, or null when that cannot be told (root not ready,
     * as early at boot) -- a decision taken once waits then.
     */
    fun present(): Boolean? {
        if (!Root.run("true").ok) return null
        return Root.runGlobal("test -f $FILE").ok
    }

    /** The file's text, null when the eWeLink app is not there (or it cannot be read). */
    fun read(): String? = Root.runGlobal("cat $FILE").takeIf { it.ok }?.output

    /** When it last changed (seconds), to read it again only then. */
    fun modified(): Long? = Root.runGlobal("stat -c %Y $FILE").output.trim().toLongOrNull()

    /** A string value, unescaped; null if not set. */
    fun string(xml: String, key: String): String? =
        Regex("<string name=\"${Regex.escape(key)}\">([^<]*)</string>").find(xml)?.groupValues?.get(1)?.let(::unescape)

    /** A boolean value; null if not set. */
    fun boolean(xml: String, key: String): Boolean? =
        Regex("<boolean name=\"${Regex.escape(key)}\" value=\"(true|false)\"\\s*/>").find(xml)?.groupValues?.get(1)?.toBoolean()

    /** How often the eWeLink app was restarted here: what tries again by itself gives up by it. */
    @Volatile var restarts = 0
        private set

    /** Sets values -- a String or a Boolean; null removes it -- restarting the eWeLink app. Null when done, else why not. */
    fun put(context: Context, values: Map<String, Any?>): String? {
        if (!Root.runGlobal("test -f $FILE").ok) return "the eWeLink app's settings are not there"
        Log.i(TAG, "changing ${values.keys} (restarting the eWeLink app)")
        var problem: String? = null
        for (attempt in 1..2) {
            problem = write(context, values) ?: break
            Log.w(TAG, "attempt $attempt: $problem")
        }
        return problem
    }

    /**
     * One go: the new file made first; then -- with OHpanel in front, so Android does not start the eWeLink app
     * again at once (as the home app in front it did, within 200 ms, read the old file and wrote it back) -- stopped,
     * the file in place, in one root command; started; and checked once it has come up.
     */
    private fun write(context: Context, values: Map<String, Any?>): String? {
        var xml = read() ?: return "the eWeLink app's settings could not be read"
        for ((key, value) in values) xml = withValue(xml, key, value)
        val tmp = File(context.cacheDir, "plain_config.xml").apply { writeText(xml) }
        // its owner as it is: the system (1000) on the second generation, the eWeLink app's own uid on the first;
        // a file it may not read, it would start over with its defaults
        val owner = Root.runGlobal("stat -c %u:%g $FILE").output.trim()
        if (!Regex("""\d+:\d+""").matches(owner)) return "the eWeLink app's settings: their owner unknown ($owner)"
        restarts++
        try {
            Root.runGlobal("am start -n ${context.packageName}/.MainActivity >/dev/null; sleep 1")
            val r = Root.runGlobal(
                "am force-stop $PACKAGE; rm -f $FILE.bak; cp ${tmp.absolutePath} $FILE.new && chown $owner $FILE.new && " +
                    "chmod 660 $FILE.new && mv $FILE.new $FILE && restorecon $FILE"
            )
            if (!r.ok) return "writing the eWeLink app's settings failed: ${r.output.take(200)}"
        } finally {
            tmp.delete()
            Root.runGlobal("am start -n $MAIN >/dev/null")
        }
        // up again with them: it writes the whole file back from what it read, so this tells whether it read ours
        Thread.sleep(6000)
        val now = read() ?: return "the eWeLink app's settings could not be read again"
        val lost = values.filter { (key, value) -> !same(current(now, key), value?.toString()) }.keys
        return if (lost.isEmpty()) null else "the eWeLink app kept its own values for $lost"
    }

    /** The same value; JSON the same however it is written (the eWeLink app writes its own back in its own form). */
    private fun same(a: String?, b: String?): Boolean {
        if (a == b) return true
        if (a == null || b == null) return false
        val ja = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(a) }.getOrNull() ?: return false
        val jb = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(b) }.getOrNull() ?: return false
        return ja == jb
    }

    private fun current(xml: String, key: String): String? =
        string(xml, key) ?: boolean(xml, key)?.toString()


    private fun withValue(xml: String, key: String, value: Any?): String {
        val k = Regex.escape(key)
        // the key as a string or a boolean, whichever it is now
        val element = Regex("\\s*(<string name=\"$k\">[^<]*</string>|<boolean name=\"$k\" value=\"(true|false)\"\\s*/>)")
        val without = xml.replace(element, "")
        val entry = when (value) {
            null -> return without
            is Boolean -> "<boolean name=\"$key\" value=\"$value\" />"
            else -> "<string name=\"$key\">${escape(value.toString())}</string>"
        }
        return without.replace("</map>", "    $entry\n</map>")
    }

    /** As Android's XmlSerializer writes a value. */
    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun unescape(s: String) =
        s.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'").replace("&apos;", "'").replace("&amp;", "&")
}
