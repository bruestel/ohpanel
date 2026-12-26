package net.bruestel.ohpanel.spotify

/** What a speaker plays. */
data class Playing(
    val playing: Boolean, val title: String, val artist: String, val album: String, val cover: String,
    /** 0 to 100; -1: not told, or not to be set */
    val volume: Int, val muted: Boolean,
    /** the playlist or album it comes from (spotify:...); empty: not known, as with Sonos */
    val list: String = "",
)

/** What the Spotify page plays on. Its functions block and throw IOException (never on the main thread). */
sealed interface Speaker {
    /** the same speaker, whatever has changed about it */
    val key: String
    val name: String
    /** ... where there is little room: rooms that play together by the first and how many more */
    val short: String get() = name
    /** its icon */
    val icon: String
    /** whether it has a volume to set, and a mute of its own */
    val hasVolume: Boolean
    val hasMute: Boolean
    /** how it is kept as the page's choice */
    val kept: String

    fun now(): Playing
    fun resume()
    fun pause()
    fun next()
    fun previous()
    fun volume(percent: Int)
    fun mute(on: Boolean)
    /** What there is to play. [known]: the stamp of what is known of it. */
    fun queue(known: String? = null): SpotifyLibrary.Queue
    /** More of it, from the place [from] on. */
    fun more(from: Int): SpotifyLibrary.Titles
    /** On to [t], one of the [queue]'s; [steps]: how many after the one that plays (before it: less than 0). */
    fun jump(t: SpotifyLibrary.Title, steps: Int)
    /** [e] from its first title or from [first] on. [titles]: its titles, from [first] on, for a speaker that may not open the list.
     *  Back once it sounds; not null: more of its titles are to be sent. */
    fun play(e: SpotifyLibrary.Entry, shuffle: Boolean, first: SpotifyLibrary.Title?, titles: () -> List<String>): Sonos.Rest?

    /** A Sonos room, or several that play together. */
    data class OfSonos(private val sonos: Sonos, val group: Sonos.Group) : Speaker {
        override val key get() = group.id
        override val name get() = group.name
        override val short get() = group.rooms.first().name + if (group.rooms.size > 1) " +${group.rooms.size - 1}" else ""
        override val icon get() = if (group.rooms.size > 1) "speaker-multiple" else "speaker"
        override val hasVolume get() = true
        override val hasMute get() = true
        override val kept get() = group.rooms.first().id
        override fun now() = sonos.now(group)
        override fun resume() = sonos.resume(group)
        override fun pause() = sonos.pause(group)
        override fun next() = sonos.next(group)
        override fun previous() = sonos.previous(group)
        override fun volume(percent: Int) = sonos.volume(group, percent)
        override fun mute(on: Boolean) = sonos.mute(group, on)
        override fun queue(known: String?) = sonos.queue(sonos.fresh(group), known)
        override fun more(from: Int) = sonos.more(sonos.fresh(group), from)
        override fun jump(t: SpotifyLibrary.Title, steps: Int) = sonos.jump(sonos.fresh(group), t, steps)
        // (as it is grouped now: a group's member told to play would leave it, the others playing on)
        override fun play(e: SpotifyLibrary.Entry, shuffle: Boolean, first: SpotifyLibrary.Title?, titles: () -> List<String>) = sonos.play(sonos.fresh(group), e.uri, shuffle, first, titles)
    }

    /** A Spotify Connect device of [account]. */
    data class OfConnect(private val connect: SpotifyConnect, val account: String, val device: SpotifyConnect.Device) : Speaker {
        companion object { const val KEPT = "connect:" }
        override val key get() = KEPT + device.id
        override val name get() = device.name
        override val icon get() = when (device.type) {
            "computer" -> "laptop"; "smartphone" -> "cellphone"; "tablet" -> "tablet"; "tv", "stb" -> "television"
            "castvideo", "castaudio" -> "cast"; "automobile" -> "car"; "gameconsole" -> "gamepad-variant"
            else -> "speaker"
        }
        override val hasVolume get() = device.volume
        override val hasMute get() = false
        // with its name: Spotify may give it another id some day
        override val kept get() = KEPT + device.id + "\n" + device.name
        override fun now() = connect.now(account, device)
        override fun resume() = connect.resume(account, device)
        override fun pause() = connect.pause(account, device)
        override fun next() = connect.next(account, device)
        override fun previous() = connect.previous(account, device)
        override fun volume(percent: Int) = connect.volume(account, device, percent)
        override fun mute(on: Boolean) = Unit
        override fun queue(known: String?) = connect.queue(account)
        override fun more(from: Int) = SpotifyLibrary.Titles(emptyList(), null)
        override fun jump(t: SpotifyLibrary.Title, steps: Int) = repeat(steps) { next() }
        override fun play(e: SpotifyLibrary.Entry, shuffle: Boolean, first: SpotifyLibrary.Title?, titles: () -> List<String>): Sonos.Rest? { connect.play(account, device, e, shuffle, first, titles); return null }
    }
}
