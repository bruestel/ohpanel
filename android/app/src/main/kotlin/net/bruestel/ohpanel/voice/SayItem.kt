package net.bruestel.ohpanel.voice

import android.content.Context
import android.util.Log
import net.bruestel.ohpanel.openhab.OpenhabClient
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/**
 * An openHAB item the panel speaks (prefs "voice": say_item, a String item; empty: none): whenever it holds a text,
 * the panel says it in the assistant's voice, the glow or the genie with it, and then sets the item to NULL -- the
 * text is said once, and the next one, even the same again, is a change. A text there when the panel connects (set
 * while it was off) is said too.
 *
 * openHAB, e.g. a rule: `Panel_Say.postUpdate("The washing machine is done.")`. Several panels on the same item each
 * say it.
 *
 * What the assistant does meanwhile goes first: the text waits until it is idle (a minute at most), then it is said;
 * several one after the other. With the voice server not reachable it is tried again for a few minutes.
 */
object SayItem {
    private const val TAG = "OHpanel.SayItem"
    private const val OWNER = "voice-say"
    private const val MAX_WAIT_MS = 60_000L
    private const val RETRY_MS = 10_000L
    private const val RETRIES = 30

    @Volatile private var app: Context? = null
    @Volatile private var client: OpenhabClient? = null
    @Volatile private var item = ""
    private val queue = LinkedBlockingQueue<String>()
    /** said or queued, the item not reset yet: the same state coming again (the snapshot) not said twice */
    @Volatile private var pending: String? = null

    /** With the panel's openHAB connection (the service starts it). */
    fun start(context: Context, openhab: OpenhabClient) {
        app = context.applicationContext
        client = openhab
        openhab.listen { name, st ->
            if (name != item || item.isEmpty()) return@listen
            val text = st.state.trim()
            if (st.undefined || text.isEmpty() || text == "NULL" || text == "UNDEF" || text == pending) return@listen
            pending = text
            queue.offer(text)
        }
        thread(name = "OHpanel.SayItem", isDaemon = true) { work() }
        // set before the connection was there: subscribed now
        item = ""
        apply(context)
    }

    /** As set: the item followed, or none. */
    fun apply(context: Context) {
        val name = context.getSharedPreferences("voice", Context.MODE_PRIVATE).getString("say_item", "").orEmpty().trim()
        if (name == item) return
        item = name
        pending = null
        queue.clear()
        client?.want(OWNER, if (name.isEmpty()) emptySet() else setOf(name))
        if (name.isNotEmpty()) Log.i(TAG, "speaking what $name says")
    }

    private fun work() {
        while (true) {
            val text = queue.take()
            val ctx = app ?: continue
            val name = item
            val until = System.currentTimeMillis() + MAX_WAIT_MS
            while (!idle() && System.currentTimeMillis() < until) Thread.sleep(300)
            Log.i(TAG, "saying $name")
            for (attempt in 0..RETRIES) {
                val done = CountDownLatch(1)
                val said = runCatching { VoiceAssistant.announce(ctx, text) { done.countDown() } }
                    .onFailure { Log.w(TAG, "say: ${it.message}") }.isSuccess
                if (said) { done.await(); break }
                if (name != item || attempt == RETRIES) break
                Thread.sleep(RETRY_MS)
            }
            // said: the item empty again (a state update, nothing behind it switched)
            if (name.isNotEmpty() && name == item) client?.update(name, "NULL")
            if (pending == text) pending = null
        }
    }

    private fun idle() = VoiceAssistant.state.value.let { it is VoiceAssistant.State.Idle || it is VoiceAssistant.State.Told }
}
