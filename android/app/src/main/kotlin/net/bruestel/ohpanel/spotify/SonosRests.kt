package net.bruestel.ohpanel.spotify

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The rest of the long lists just started, sent to the speakers beside what else is done ([Sonos.Rest]): one for all pages,
 * as two may play on the same speaker. A list started ends only what is still sent to the same rooms. For one thread.
 * A speaker answers nothing while it takes titles: it is left alone at first ([firstMs]: what plays is asked for), then after
 * each few for as long as they took ([leastMs] at least), for whoever asks or tells it something.
 */
internal class SonosRests(private val firstMs: Long = 1500, private val leastMs: Long = 300) {
    private class One(val rest: Sonos.Rest, val scope: CoroutineScope, val fail: (Throwable) -> Unit) { var job: Job? = null }
    private val all = ArrayList<One>()
    /** one list started, or one group changed, at a time */
    private val turn = Mutex()

    /** [start] plays a list in [rooms] and tells what of it is still to be sent; that is sent in [scope]. */
    suspend fun play(rooms: List<Sonos.Room>, scope: CoroutineScope, fail: (Throwable) -> Unit, start: () -> Sonos.Rest?): Result<Unit> = turn.withLock {
        // (nothing of the list before into the new one)
        stop(rooms)
        withContext(Dispatchers.IO) { runCatching(start) }.map { rest -> if (rest != null) send(One(rest, scope, fail)) }
    }

    /**
     * [change] takes the rooms [moved] out of their group or into [g]. What is being sent to any of them waits meanwhile and
     * goes on to the rooms that stay, whichever of them leads now; a room gone elsewhere alone leaves its queue behind.
     */
    suspend fun regroup(sonos: Sonos, g: Sonos.Group, moved: List<Sonos.Room>, change: () -> Unit): Result<Unit> = turn.withLock {
        val waiting = stop(g.rooms + moved)
        val done = withContext(Dispatchers.IO) { runCatching(change) }
        for (one in waiting) {
            val was = one.rest.group
            val stay = if (done.isFailure) was.rooms else was.rooms.filter { r -> moved.none { it.id == r.id } }
            if (stay.isEmpty()) continue
            val now = withContext(Dispatchers.IO) {
                runCatching { sonos.fresh(Sonos.Group(was.id, stay.first().ip, stay)) }.getOrNull()
            } ?: was
            send(One(one.rest.to(now), one.scope, one.fail))
        }
        done
    }

    private fun send(one: One) {
        all += one
        one.job = one.scope.launch {
            delay(firstMs)
            while (isActive) {
                val from = System.nanoTime()
                if (!withContext(Dispatchers.IO) { runCatching { one.rest.send() } }.onFailure(one.fail).getOrDefault(false)) break
                delay(((System.nanoTime() - from) / 1_000_000).coerceAtLeast(leastMs))
            }
            all -= one
        }
    }

    /** What is being sent to any of [rooms], ended (the call under way comes to its end). */
    private suspend fun stop(rooms: List<Sonos.Room>): List<One> {
        val ids = rooms.map { it.id }.toSet()
        val some = all.filter { one -> one.rest.group.id in ids || one.rest.group.rooms.any { it.id in ids } }
        for (one in some) { one.job?.cancelAndJoin(); all -= one }
        return some
    }
}
