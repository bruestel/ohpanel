package net.bruestel.ohpanel.screen

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import android.view.TextureView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.burgstaller.okhttp.AuthenticationCacheInterceptor
import com.burgstaller.okhttp.CachingAuthenticatorDecorator
import com.burgstaller.okhttp.DispatchingAuthenticator
import com.burgstaller.okhttp.basic.BasicAuthenticator
import com.burgstaller.okhttp.digest.CachingAuthenticator
import com.burgstaller.okhttp.digest.DigestAuthenticator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.bruestel.ohpanel.openhab.OpenhabConfig
import net.bruestel.ohpanel.openhab.OpenhabHttp
import net.bruestel.ohpanel.openhab.Transports
import net.bruestel.ohpanel.voice.ServerTrust
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * One address played for a video page: a clip (its end, pausing, seeking) or a camera's stream (rtsp, HLS, MJPEG, an
 * mp4 without an end), which is taken up again when it breaks off. [run] plays as long as it is not cancelled; the
 * player is there only meanwhile -- the panel's one video decoder and the camera's connection are let go with it.
 */
@OptIn(UnstableApi::class)
class VideoPlayback(private val context: Context, val address: String, private val repeat: Boolean, private val keepOn: Boolean, soundOn: Boolean, private val volumeAtStart: Int,
                    private val verifyTls: Boolean) {
    companion object {
        private const val TAG = "OHpanel.Video"
        private const val STALLED_MS = 12_000L
        private const val RETRY_MS = 2_000L
        private const val RETRY_MAX_MS = 30_000L

        /** A video that is watched keeps the screen bright (ScreenKeeper) and its page open (home_after). */
        val watched = MutableStateFlow(false)

        private val web: OkHttpClient by lazy {
            OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
        }
        /** For a camera whose certificate is not to be checked ("tls_verify": false). */
        private val webAny: OkHttpClient by lazy {
            web.newBuilder().sslSocketFactory(CameraTls.any.socketFactory, ServerTrust.trustAll()).hostnameVerifier { _, _ -> true }.build()
        }
    }

    /** Squared: half way sounds half as loud (the player's own number is the amplitude). */
    private fun loudness(percent: Int) = (percent / 100f) * (percent / 100f)

    enum class Phase { LOADING, PLAYING, PAUSED, ENDED, FAILED }

    var phase by mutableStateOf(Phase.LOADING); private set
    /** the player, for the view that shows it; null for a camera's pictures ([frame]) and while none is there */
    var player by mutableStateOf<ExoPlayer?>(null); private set
    var frame by mutableStateOf<ImageBitmap?>(null); private set
    var width by mutableStateOf(0); private set
    var height by mutableStateOf(0); private set
    /** a clip's length; 0: a stream */
    var duration by mutableLongStateOf(0L); private set
    var position by mutableLongStateOf(0L); private set
    var hasSound by mutableStateOf(false); private set
    var sound by mutableStateOf(soundOn); private set
    /** the first picture is there */
    var showing by mutableStateOf(false); private set
    /** it plays or tries to: the page in view, the screen on (else nothing moves on it, not even the waiting circle) */
    var running by mutableStateOf(false); private set

    private var resumeAt = 0L
    private var paused = false
    /** a stream paused: not fetched at all, its last picture kept; on again, it plays what is live then */
    private val held = MutableStateFlow(false)
    private val clip get() = duration > 0
    /** where the player shows, for a stream's last picture when it is paused */
    var view: TextureView? = null

    /** This video's own volume, 0 to 100 % of the panel's; it stays until the page closes. */
    var volume by mutableStateOf(volumeAtStart); private set

    fun toggleSound() {
        // on, but turned all the way down: heard again
        if (sound && volume == 0) volume = volumeAtStart else sound = !sound
        player?.let(::applySound)
    }

    fun turnTo(percent: Int) { volume = percent.coerceIn(0, 100); player?.let { it.volume = loudness(volume) } }

    /** Paused or on; ended: from the start. A stream paused lets go of its connection, and on again plays what is live. */
    fun toggle() {
        if (!clip && phase != Phase.ENDED) {
            if (held.value) { held.value = false; phase = Phase.LOADING; return }
            if (player != null) frame = view?.takeIf { it.isAvailable }?.bitmap?.asImageBitmap()
            held.value = true; phase = Phase.PAUSED; watched.value = false
            return
        }
        val p = player ?: return
        if (p.playbackState == Player.STATE_ENDED) { p.seekTo(0); paused = false } else paused = !paused
        p.playWhenReady = !paused
        look(p)
    }

    fun seek(to: Long) { player?.let { it.seekTo(to.coerceIn(0, duration)); position = to; look(it) } }

    // off: not decoded at all
    private fun applySound(p: ExoPlayer) {
        p.volume = loudness(volume)
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !sound).build()
    }

    suspend fun run() {
        var wait = RETRY_MS
        running = true
        try {
            while (true) {
                if (held.value) { phase = Phase.PAUSED; watched.value = false; held.first { !it }; wait = RETRY_MS }
                phase = Phase.LOADING
                val since = System.currentTimeMillis()
                try {
                    if (playUnlessHeld()) continue
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()   // the page left, its connection cut: nothing went wrong
                    Log.w(TAG, "${VideoSource.shown(address)}: ${reason(e)}")
                }
                watched.value = false
                phase = Phase.FAILED
                if (System.currentTimeMillis() - since > 30_000) wait = RETRY_MS   // it had played: soon again
                withTimeoutOrNull(wait) { held.first { it } }   // paused while it waits: no new try
                wait = minOf(wait * 2, RETRY_MAX_MS)
            }
        } finally {
            // the screen off or the page left: back, a paused stream plays what is live then, not an old picture
            running = false; watched.value = false; phase = Phase.LOADING; showing = false; held.value = false; frame = null
        }
    }

    /** It plays until it fails or is paused; true: paused (a stream). */
    private suspend fun playUnlessHeld(): Boolean = coroutineScope {
        var byPause = false   // (paused and on again before it has stopped: still not a failure)
        val job = launch { play() }
        val stop = launch { held.first { it }; byPause = true; job.cancel() }
        job.join(); stop.cancel()
        byPause
    }

    /** Why, without the address, which may hold a password. */
    private fun reason(e: Throwable): String = generateSequence(e) { it.cause }.take(4)
        .joinToString(" < ") { t -> (if (t is PlaybackException) t.errorCodeName else t.javaClass.simpleName) +
            (if (t is PlaybackException) "" else t.message?.replace(Regex("\\S+://\\S+"), "(address)")?.let { ": ${it.take(120)}" }.orEmpty()) }

    /** Where it is fetched and with what: a path on openHAB, or an address there, with its token. */
    private class From(val url: String, val client: OkHttpClient)

    private fun from(): From {
        val cfg = OpenhabConfig(context).cfg()
        val base = cfg.url.trimEnd('/')
        if (address.startsWith("/") && !cfg.configured) error("openHAB is not set up")
        val (url, who) = VideoSource.login(address)
        val atOpenhab = address.startsWith("/") || (cfg.configured && VideoSource.sameServer(address, base))
        // openHAB's with what it trusts, but threads and connections of its own: its transport is made anew now and then
        val client = (if (!atOpenhab) (if (verifyTls) web else webAny) else Transports.of(cfg).client.newBuilder()
            .dispatcher(Dispatcher()).connectionPool(ConnectionPool()).connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build())
        if (who != null) return From(url, withLogin(client, url, who.first, who.second))   // a login given: that, no token
        if (!atOpenhab) return From(url, client)
        return From(if (address.startsWith("/")) base + address else url, client.newBuilder().addInterceptor { chain ->
            // a playlist may name other servers: the token to openHAB alone
            val q = chain.request()
            chain.proceed(if (!VideoSource.sameServer(q.url.toString(), base)) q else q.newBuilder().header("X-OpenHAB-Source", OpenhabHttp.source)
                .apply { if (cfg.token.isNotEmpty()) header("Authorization", "Bearer ${cfg.token}") }.build())
        }.build())
    }

    /** The login as the server asks for it, Basic or Digest (many cameras), and to that server alone. */
    private fun withLogin(client: OkHttpClient, url: String, user: String, password: String): OkHttpClient {
        val who = com.burgstaller.okhttp.digest.Credentials(user, password)
        val asked = DispatchingAuthenticator.Builder().with("digest", DigestAuthenticator(who)).with("basic", BasicAuthenticator(who)).build()
        val told = ConcurrentHashMap<String, CachingAuthenticator>()
        val answer = CachingAuthenticatorDecorator(asked, told)
        return client.newBuilder().addInterceptor(AuthenticationCacheInterceptor(told))
            .authenticator { route, r -> if (VideoSource.sameServer(r.request.url.toString(), url)) answer.authenticate(route, r) else null }.build()
    }

    private suspend fun play() {
        var kind = VideoSource.kind(address)
        if (kind == VideoSource.Kind.RTSP) {
            // over TCP: nothing lost on the WiFi, no ports for the camera to reach the panel at
            return playWith(RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(8000)
                .setSocketFactory(RtspRepair.Sockets(if (address.startsWith("rtsps://")) CameraTls(verifyTls) else null))
                .createMediaSource(MediaItem.fromUri(VideoSource.withPort(address))), live = true)
        }
        val from = withContext(Dispatchers.IO) { from() }
        if (kind == VideoSource.Kind.ASK) {
            // what it is only the answer says: a camera's pictures are read from this very one
            val call = from.client.newCall(Request.Builder().url(from.url).build())
            val pictures = coroutineScope {
                // the page left: the connection cut at once, which ends a read that waits for the camera
                val cut = launch { try { awaitCancellation() } finally { call.cancel() } }
                try {
                    val r = withContext(Dispatchers.IO) { call.execute() }
                    if (!r.isSuccessful) { r.close(); error("HTTP ${r.code}") }
                    val type = r.header("Content-Type").orEmpty()
                    val boundary = VideoSource.boundary(type)
                    if (boundary != null) pictures(r, boundary)
                    else if (type.startsWith("image/")) error("a single picture ($type): an image page shows it")
                    kind = VideoSource.kindOf(type)
                    boundary != null
                } finally { cut.cancel() }
            }
            if (pictures) return
        }
        val http = OkHttpDataSource.Factory(from.client)
        val item = MediaItem.fromUri(from.url)
        playWith(if (kind == VideoSource.Kind.HLS) HlsMediaSource.Factory(http).createMediaSource(item)
            else ProgressiveMediaSource.Factory(http).createMediaSource(item), live = false)
    }

    /** A camera's pictures (MJPEG), each shown as it comes. */
    private suspend fun pictures(r: Response, boundary: String) {
        hasSound = false; duration = 0
        try {
            withContext(Dispatchers.IO) {
                val reader = MjpegReader(r.body!!.byteStream(), boundary)
                val options = BitmapFactory.Options()
                while (isActive) {
                    val bytes = reader.next()
                    options.inJustDecodeBounds = true
                    options.inSampleSize = 1   // the last picture's: not on this one's size
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    // a camera's large pictures no larger than the screen needs
                    while (options.outWidth / (options.inSampleSize * 2) >= 1000) options.inSampleSize *= 2
                    options.inJustDecodeBounds = false
                    val pic = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap() ?: continue
                    withContext(Dispatchers.Main) {
                        width = pic.width; height = pic.height; frame = pic; showing = true; phase = Phase.PLAYING; watched.value = keepOn
                    }
                }
            }
        } finally { r.close() }
    }

    private suspend fun playWith(source: MediaSource, live: Boolean) {
        // a stream shown as soon as it can be; little kept ahead, the panel's memory is small
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(if (live) 1_000 else 10_000, if (live) 4_000 else 20_000, if (live) 200 else 1_000, if (live) 500 else 2_000)
            .setTargetBufferBytes(16 * 1024 * 1024).setPrioritizeTimeOverSizeThresholds(false).build()
        val p = ExoPlayer.Builder(context).setLoadControl(load).build()
        var failed: PlaybackException? = null
        val since = System.currentTimeMillis()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { failed = error }
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) { width = Math.round(size.width * size.pixelWidthHeightRatio); height = size.height }
            }
            override fun onRenderedFirstFrame() {
                if (!showing) Log.i(TAG, "first picture after ${System.currentTimeMillis() - since} ms")
                showing = true; frame = null   // a paused stream's last picture: the live one now
            }
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { hasSound = tracks.containsType(C.TRACK_TYPE_AUDIO) }
            override fun onEvents(player: Player, events: Player.Events) { look(p) }
        })
        try {
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false)
            applySound(p)
            // no larger than the screens show (they have 750 lines at most): a TV stream's 1080p at 50 a second was more
            // than the first generation decodes in time, half its pictures left out
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setMaxVideoSize(1280, 720).build()
            p.repeatMode = if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            p.setMediaSource(source, if (resumeAt > 0) resumeAt else C.TIME_UNSET)
            p.playWhenReady = !paused
            p.prepare()
            player = p
            var moved = System.currentTimeMillis(); var at = -1L
            while (currentCoroutineContext().isActive) {
                failed?.let { throw it }
                look(p)
                // a stream does not end: its server went
                if (p.playbackState == Player.STATE_ENDED && !clip) error("the stream ended")
                // nothing more comes, and nobody says so (the camera's WiFi gone)
                val now = System.currentTimeMillis()
                if (p.currentPosition != at || !p.playWhenReady || p.playbackState == Player.STATE_ENDED) { at = p.currentPosition; moved = now }
                else if (now - moved > STALLED_MS) error("nothing came for ${STALLED_MS / 1000} s")
                delay(250)
            }
        } finally {
            // the screen off or another page over it: a clip goes on from here
            // (not got as far as its length: from where it was before)
            if (p.playbackState == Player.STATE_ENDED) resumeAt = 0 else if (clip) resumeAt = p.currentPosition
            player = null; showing = false
            p.videoDecoderCounters?.let { n ->
                n.ensureUpdated()
                Log.i(TAG, "${VideoSource.shown(address)}: $width x $height, ${n.renderedOutputBufferCount} pictures shown, " +
                    "${n.droppedBufferCount + n.skippedOutputBufferCount} left out")
            }
            p.release()
        }
    }

    private fun look(p: ExoPlayer) {
        duration = if (p.duration != C.TIME_UNSET && !p.isCurrentMediaItemLive) p.duration else 0
        position = if (clip) p.currentPosition else 0
        phase = when {
            p.playerError != null -> Phase.FAILED
            p.playbackState == Player.STATE_ENDED -> Phase.ENDED
            !p.playWhenReady -> Phase.PAUSED
            p.playbackState == Player.STATE_READY -> Phase.PLAYING
            else -> Phase.LOADING
        }
        watched.value = showing && (phase == Phase.PLAYING || phase == Phase.LOADING) && (keepOn || (clip && !repeat))
    }
}
