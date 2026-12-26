package net.bruestel.ohpanel.spotify

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * The Sonos speakers of the house, spoken to at home (UPnP, port 1400): Spotify's own API may not control them. What
 * they play from Spotify they fetch with the account set up in the Sonos app, whichever account the panel shows.
 * Blocks: never on the main thread. Throws IOException where a speaker does not answer, [Fault] where it says no.
 */
class Sonos(
    private val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build(),
    /** between two looks whether the speakers have done what they were told */
    private val waitMs: Long = 250,
) {
    data class Room(val id: String, val name: String, val ip: String)

    /** Rooms that play together (or one alone): its coordinator is told what to play. A stereo pair is one room. */
    data class Group(val id: String, val ip: String, val rooms: List<Room>) {
        val name: String get() = rooms.joinToString(" + ") { it.name }
    }

    class Fault(val code: Int) : IOException("Sonos: error $code")

    companion object {
        const val PORT = 1400
        /** Spotify's number among Sonos' services (2311: everywhere but the USA; the speakers take it there as well) */
        private const val SERVICE = 2311
        private const val DIDL = """<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" """ +
            """xmlns:r="urn:schemas-rinconnetworks-com:metadata-1-0/" xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/">"""
        private val XML = "text/xml; charset=\"utf-8\"".toMediaType()
        private const val AV = "AVTransport"
        private const val VOLUME = "GroupRenderingControl"
        private const val TOPOLOGY = "ZoneGroupTopology"
        /** how many titles a speaker is sent in one go: it would take 16, but looks each up at Spotify (0.3 s) and answers nothing meanwhile */
        private const val STEP = 4
        /** how far before its place in the list a title is looked for in the queue */
        private const val LOOK = 60
        /** how many of the titles played already are told */
        private const val PLAYED = 100
        private val SPOTIFY = Regex("spotify(?::|%3a)(track|episode)(?::|%3a)(\\w+)", RegexOption.IGNORE_CASE)
        private val NONE = setOf(701, 711)
        private const val WAITS = 16

        internal fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        internal fun unescape(s: String): String = Regex("&(#x?[0-9a-fA-F]+|lt|gt|quot|apos|amp);").replace(s) { m ->
            when (val e = m.groupValues[1]) {
                "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "amp" -> "&"
                else -> runCatching { String(Character.toChars(if (e[1] == 'x') e.drop(2).toInt(16) else e.drop(1).toInt())) }.getOrDefault("")
            }
        }
        /** An element's text, still escaped once less. */
        private fun text(xml: String, tag: String): String =
            Regex("<$tag(?:\\s[^>]*)?>(.*?)</$tag>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.let(::unescape).orEmpty()
        private fun attributes(tag: String) = Regex("(\\w+)=\"([^\"]*)\"").findAll(tag).associate { it.groupValues[1] to unescape(it.groupValues[2]) }

        /** Speakers that answer in the panel's own network (SSDP): their addresses. */
        fun search(ms: Int = 2500): List<String> {
            val found = LinkedHashSet<String>()
            val ask = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n".toByteArray()
            DatagramSocket().use { s ->
                val to = InetAddress.getByName("239.255.255.250")
                repeat(2) { s.send(DatagramPacket(ask, ask.size, to, 1900)) }
                val end = System.nanoTime() + ms * 1_000_000L
                val buf = ByteArray(2048)
                while (true) {
                    val left = ((end - System.nanoTime()) / 1_000_000).toInt()
                    if (left <= 0) break
                    s.soTimeout = left
                    val p = DatagramPacket(buf, buf.size)
                    try { s.receive(p) } catch (e: java.net.SocketTimeoutException) { break }
                    if ("Sonos" in String(p.data, 0, p.length)) p.address.hostAddress?.let { found += it }
                }
            }
            return found.toList()
        }
    }

    /** All that play together or alone, as any speaker at [ip] tells them, by name. */
    fun groups(ip: String): List<Group> {
        val state = text(call(ip, TOPOLOGY, "GetZoneGroupState"), "ZoneGroupState")
        return Regex("<ZoneGroup\\s([^>]*)>(.*?)</ZoneGroup>", RegexOption.DOT_MATCHES_ALL).findAll(state).mapNotNull { g ->
            val coordinator = attributes(g.groupValues[1])["Coordinator"].orEmpty()
            val members = Regex("<ZoneGroupMember\\s([^>]*)>").findAll(g.groupValues[2]).map { attributes(it.groupValues[1]) }.toList()
            fun ipOf(a: Map<String, String>) = Regex("//([^:/]+)").find(a["Location"].orEmpty())?.groupValues?.get(1).orEmpty()
            val at = members.firstOrNull { it["UUID"] == coordinator }?.let(::ipOf).orEmpty()
            // a pair's second speaker, a subwoofer, a bridge: there, but no room of their own
            val rooms = members.filter { it["Invisible"] != "1" }.map { Room(it["UUID"].orEmpty(), it["ZoneName"].orEmpty(), ipOf(it)) }
                .sortedBy { it.id != coordinator }
            if (at.isEmpty() || rooms.isEmpty()) null else Group(coordinator, at, rooms)
        }.sortedBy { it.name.lowercase() }.toList()
    }

    fun now(g: Group): Playing {
        val state = text(call(g.ip, AV, "GetTransportInfo", "InstanceID" to 0), "CurrentTransportState")
        val meta = text(call(g.ip, AV, "GetPositionInfo", "InstanceID" to 0), "TrackMetaData")
        val art = text(meta, "upnp:albumArtURI")
        return Playing(
            state == "PLAYING" || state == "TRANSITIONING", text(meta, "dc:title"), text(meta, "dc:creator"), text(meta, "upnp:album"),
            if (art.startsWith("/")) "http://${g.ip}:$PORT$art" else art,
            runCatching { text(call(g.ip, VOLUME, "GetGroupVolume", "InstanceID" to 0), "CurrentVolume").toInt() }.getOrDefault(-1),
            runCatching { text(call(g.ip, VOLUME, "GetGroupMute", "InstanceID" to 0), "CurrentMute") == "1" }.getOrDefault(false),
        )
    }

    fun resume(g: Group) { call(g.ip, AV, "Play", "InstanceID" to 0, "Speed" to 1) }
    fun pause(g: Group) { call(g.ip, AV, "Pause", "InstanceID" to 0) }
    /** The next title; nothing at the last one (711: there is none), or with what knows no titles (701: a radio). */
    fun next(g: Group) { try { call(g.ip, AV, "Next", "InstanceID" to 0) } catch (e: Fault) { if (e.code !in NONE) throw e } }
    /** The title before; the first one from its start. */
    fun previous(g: Group) {
        try { call(g.ip, AV, "Previous", "InstanceID" to 0) } catch (e: Fault) {
            if (e.code !in NONE) throw e
            try { call(g.ip, AV, "Seek", "InstanceID" to 0, "Unit" to "REL_TIME", "Target" to "0:00:00") } catch (e: Fault) { if (e.code !in NONE) throw e }
        }
    }
    fun mute(g: Group, on: Boolean) { call(g.ip, VOLUME, "SetGroupMute", "InstanceID" to 0, "DesiredMute" to if (on) 1 else 0) }
    fun volume(g: Group, percent: Int) {
        // the rooms keep their volumes to each other as they are now
        call(g.ip, VOLUME, "SnapshotGroupVolume", "InstanceID" to 0)
        call(g.ip, VOLUME, "SetGroupVolume", "InstanceID" to 0, "DesiredVolume" to percent.coerceIn(0, 100))
    }

    /**
     * A playlist or an album ([uri]: spotify:playlist:..., spotify:album:...) played in place of the queue. One the
     * speakers' account may not open (another's private playlist): its [titles] one by one. The queue there is kept
     * until the new one is in. From [first] on, where given; the [titles] are those from it on then.
     * Back once it sounds; of a long list sent one by one the rest is still to be sent.
     */
    fun play(g: Group, uri: String, shuffle: Boolean, first: SpotifyLibrary.Title? = null, titles: () -> List<String>): Rest? {
        // shuffled still from the list before, Sonos would mix the new titles among the old ones, and of those the wrong ones went
        // (what plays now may know no order: a radio)
        val order = try { text(call(g.ip, AV, "GetTransportSettings", "InstanceID" to 0), "PlayMode") } catch (e: Fault) { "" }
        val mixed = order.startsWith("SHUFFLE")
        if (mixed) order(g, "NORMAL")
        val before: Int
        val rest = ArrayDeque<String>()
        var added: Int
        val whole: Boolean
        try {
            before = queued(g)
            // (the liked songs are the panel's account's, no list the speakers could open)
            added = if (uri == SpotifyLibrary.LIKED.uri) 0 else try { addList(g, uri) } catch (e: Fault) { 0 }
            whole = added > 0
            if (added == 0) {
                // (shuffled here: it begins with one of the first few sent, the others not there yet)
                rest += titles().filter { it.startsWith("spotify:track:") || it.startsWith("spotify:episode:") }.let { if (shuffle && first == null) it.shuffled() else it }
                if (rest.isEmpty()) throw IOException("Sonos: nothing to play")
                added = addTitles(g, rest)
                if (added == 0) throw IOException("Sonos: nothing to play")
            }
        } catch (e: Exception) {
            // what is there plays on as it did
            if (mixed) runCatching { order(g, order) }
            throw e
        }
        if (before > 0) call(g.ip, AV, "RemoveTrackRangeFromQueue", "InstanceID" to 0, "UpdateID" to 0, "StartingIndex" to 1, "NumberOfTracks" to before)
        call(g.ip, AV, "SetAVTransportURI", "InstanceID" to 0, "CurrentURI" to "x-rincon-queue:${g.id}#0", "CurrentURIMetaData" to "")
        order(g, if (shuffle) "SHUFFLE_NOREPEAT" else "NORMAL")
        call(g.ip, AV, "Seek", "InstanceID" to 0, "Unit" to "TRACK_NR", "Target" to
            if (first != null) (if (whole) place(g, first, added) else 1) else if (shuffle && whole) (1..added).random() else 1)
        resume(g)
        return if (rest.isEmpty()) null else Rest(g, rest)
    }

    private fun order(g: Group, mode: String) { call(g.ip, AV, "SetPlayMode", "InstanceID" to 0, "NewPlayMode" to mode) }

    /** What of a list just started is still to be sent to [group]. */
    inner class Rest internal constructor(val group: Group, private val titles: ArrayDeque<String>) {
        /** Some of it sent; whether there is more. */
        fun send(): Boolean { addTitles(group, titles); return titles.isNotEmpty() }
        /** the same for [now], the group as it is by now */
        internal fun to(now: Group) = Rest(now, titles)
    }

    /**
     * The queue around the title that plays; shuffled, Sonos has it in the order it plays. Nothing where something else than the
     * queue plays (a radio, a phone's Spotify).
     */
    fun queue(g: Group, known: String? = null): SpotifyLibrary.Queue {
        if (!ownQueue(g)) return SpotifyLibrary.Queue(emptyList(), 0, null)
        val at = ((text(call(g.ip, AV, "GetPositionInfo", "InstanceID" to 0), "Track").toIntOrNull() ?: 1) - 1).coerceAtLeast(0)
        // a long one takes its time to tell: only where it has changed
        if (!known.isNullOrEmpty() && stamp(browse(g, 0, 1, "")) == known) return SpotifyLibrary.Queue(null, at, null, known)
        val from = (at - PLAYED).coerceAtLeast(0)
        val a = browse(g, from, at - from + SpotifyLibrary.STEP, "*")
        val t = titles(g, a, from)
        return SpotifyLibrary.Queue(t.titles, at, t.next, stamp(a))
    }

    fun more(g: Group, from: Int): SpotifyLibrary.Titles = titles(g, browse(g, from, SpotifyLibrary.STEP, "*"), from)

    /** how many titles, and Sonos' count of the queue's changes */
    private fun stamp(queue: String) = text(queue, "TotalMatches") + "/" + text(queue, "UpdateID")

    private fun browse(g: Group, from: Int, count: Int, filter: String) = call(g.ip, "ContentDirectory", "Browse", "ObjectID" to "Q:0",
        "BrowseFlag" to "BrowseDirectChildren", "Filter" to filter, "StartingIndex" to from, "RequestedCount" to count, "SortCriteria" to "")

    private fun titles(g: Group, a: String, from: Int): SpotifyLibrary.Titles {
        val titles = text(a, "Result").split("<item ").drop(1).mapIndexed { i, t ->
            val art = text(t, "upnp:albumArtURI")
            val id = SPOTIFY.find(text(t, "res"))
            SpotifyLibrary.Title(from + i, id?.let { "spotify:${it.groupValues[1]}:${it.groupValues[2]}" }.orEmpty(), text(t, "dc:title"), text(t, "dc:creator"),
                if (art.startsWith("/")) "http://${g.ip}:$PORT$art" else art)
        }
        val next = from + titles.size
        return SpotifyLibrary.Titles(titles, if (titles.isEmpty() || next >= (text(a, "TotalMatches").toIntOrNull() ?: 0)) null else next)
    }

    /** whether the speakers play from their queue, not what a phone's Spotify sends them title by title, nor a radio */
    private fun ownQueue(g: Group) = text(call(g.ip, AV, "GetMediaInfo", "InstanceID" to 0), "CurrentURI").startsWith("x-rincon-queue:")

    /** On to [t], [steps] titles after the one that plays; where the queue is Spotify's, title by title. */
    fun jump(g: Group, t: SpotifyLibrary.Title, steps: Int) {
        if (!ownQueue(g)) return repeat(steps) { next(g) }
        call(g.ip, AV, "Seek", "InstanceID" to 0, "Unit" to "TRACK_NR", "Target" to t.at + 1)
        resume(g)
    }

    /** [g] as its first room is grouped now: someone may have grouped it otherwise since. */
    fun fresh(g: Group): Group = groups(g.ip).firstOrNull { it.has(g.rooms.first().id) } ?: g

    private fun Group.has(room: String) = rooms.any { it.id == room }

    /** [room] plays along with [g]. Back once it does: the speakers say yes before they have done it. */
    fun join(room: Room, g: Group) {
        if (g.has(room.id)) return
        call(room.ip, AV, "SetAVTransportURI", "InstanceID" to 0, "CurrentURI" to "x-rincon:${g.id}", "CurrentURIMetaData" to "")
        until { groups(g.ip).any { it.has(room.id) && it.has(g.rooms.first().id) } }
    }

    /** [room] out of [g], silent; the others play on (the coordinator hands over to one of them). */
    fun leave(room: Room, g: Group) {
        val other = g.rooms.firstOrNull { it.id != room.id } ?: return
        call(room.ip, AV, "BecomeCoordinatorOfStandaloneGroup", "InstanceID" to 0)
        until { groups(other.ip).none { it.has(room.id) && it.has(other.id) } }
    }

    private fun until(done: () -> Boolean) {
        repeat(WAITS) { if (done()) return; Thread.sleep(waitMs) }
        if (!done()) throw IOException("Sonos: no answer")
    }

    private fun queued(g: Group) = text(call(g.ip, "ContentDirectory", "Browse", "ObjectID" to "Q:0", "BrowseFlag" to "BrowseDirectChildren",
        "Filter" to "", "StartingIndex" to 0, "RequestedCount" to 1, "SortCriteria" to ""), "TotalMatches").toIntOrNull() ?: 0

    /** Where [t] is in the queue, from 1, of the list's [added] titles: those not to be had here are left out of it, so it may be before its place. */
    private fun place(g: Group, t: SpotifyLibrary.Title, added: Int): Int {
        val from = (t.at - LOOK).coerceAtLeast(0)
        val there = runCatching {
            text(call(g.ip, "ContentDirectory", "Browse", "ObjectID" to "Q:0", "BrowseFlag" to "BrowseDirectChildren",
                "Filter" to "*", "StartingIndex" to from, "RequestedCount" to LOOK + 1, "SortCriteria" to ""), "Result")
        }.getOrDefault("").split("<item ").drop(1)
        val id = t.uri.substringAfterLast(':')
        val i = there.indexOfLast { id in it }   // (the same title twice: the one nearer its place)
        return (if (i >= 0) from + i else t.at).coerceIn(0, added - 1) + 1
    }

    private fun addList(g: Group, uri: String): Int {
        val encoded = encode(uri)
        val album = uri.startsWith("spotify:album:")
        val prefix = if (album) "x-rincon-cpcontainer:1004206c" else "x-rincon-cpcontainer:1006206c"
        val meta = meta((if (album) "00040000" else "1006206c") + encoded, if (album) "object.container.album.musicAlbum" else "object.container.playlistContainer")
        return text(call(g.ip, AV, "AddURIToQueue", "InstanceID" to 0, "EnqueuedURI" to prefix + encoded, "EnqueuedURIMetaData" to meta,
            "DesiredFirstTrackNumberEnqueued" to 0, "EnqueueAsNext" to 0), "NumTracksAdded").toIntOrNull() ?: 0
    }

    /** The next few of [rest] into the queue; how many the speaker took (one not to be had there is left out). */
    private fun addTitles(g: Group, rest: ArrayDeque<String>): Int {
        while (rest.isNotEmpty()) {
            val some = List(minOf(STEP, rest.size)) { rest.removeFirst() }
            val uris = some.joinToString(" ") { encode(it) }
            val metas = some.joinToString(" ") { meta("00032020" + encode(it), "object.item.audioItem.musicTrack") }
            val n = try {
                text(call(g.ip, AV, "AddMultipleURIsToQueue", "InstanceID" to 0, "UpdateID" to 0, "NumberOfURIs" to some.size, "EnqueuedURIs" to uris,
                    "EnqueuedURIsMetaData" to metas, "ContainerURI" to "", "ContainerMetaData" to "", "DesiredFirstTrackNumberEnqueued" to 0,
                    "EnqueueAsNext" to 0), "NumTracksAdded").toIntOrNull() ?: 0
            } catch (e: Fault) { if (rest.isEmpty()) throw e else 0 }
            if (n > 0) return n
        }
        return 0
    }

    private fun encode(uri: String) = uri.replace(":", "%3a")
    private fun meta(id: String, kind: String) = """$DIDL<item id="$id" parentID="-1" restricted="true"><dc:title></dc:title><upnp:class>$kind</upnp:class>""" +
        """<desc id="cdudn" nameSpace="urn:schemas-rinconnetworks-com:metadata-1-0/">SA_RINCON${SERVICE}_X_#Svc$SERVICE-0-Token</desc></item></DIDL-Lite>"""

    private fun call(ip: String, service: String, action: String, vararg args: Pair<String, Any>): String {
        val path = when (service) {
            TOPOLOGY -> "/ZoneGroupTopology"
            "ContentDirectory" -> "/MediaServer/ContentDirectory"
            else -> "/MediaRenderer/$service"
        }
        val type = "urn:schemas-upnp-org:service:$service:1"
        val body = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>""" +
            "<u:$action xmlns:u=\"$type\">" + args.joinToString("") { (k, v) -> "<$k>${escape(v.toString())}</$k>" } + "</u:$action></s:Body></s:Envelope>"
        val r = Request.Builder().url("http://$ip:$PORT$path/Control").header("SOAPACTION", "\"$type#$action\"").post(body.toRequestBody(XML)).build()
        http.newCall(r).execute().use { a ->
            val answer = a.body?.string().orEmpty()
            if (a.isSuccessful) return answer
            throw Fault(text(answer, "errorCode").toIntOrNull() ?: a.code)
        }
    }
}
