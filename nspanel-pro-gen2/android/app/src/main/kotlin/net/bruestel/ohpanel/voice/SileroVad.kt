package net.bruestel.ohpanel.voice

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Silero VAD (v5, 16 kHz; github.com/snakers4/silero-vad, MIT License: assets/licenses/SILERO-VAD.txt): how likely
 * 32 ms of sound are speech -- speech, not loudness: music or a TV under the words is not taken for them. The network
 * computed here, as its ONNX graph does it (its 16 kHz branch), with its weights from assets/vad/silero_vad.bin (float32,
 * little endian, in the order read below):
 *
 * 512 new samples and the last 64 before them -> padded by reflection (64 more) -> an STFT (256 wide, every 128: 4
 * frames, 129 magnitudes; the model's convolution basis is a periodic Hann window times the DFT, so an FFT here and
 * the basis left out of the file) -> four convolutions (3 wide; strides 1, 2, 2, 1; ReLU) -> an LSTM cell (128,
 * its state kept from chunk to chunk) -> ReLU, a 1x1 convolution, a sigmoid.
 */
class SileroVad private constructor(private val w: FloatArray) {
    companion object {
        const val CHUNK = 512
        private const val CONTEXT = 64
        private const val PAD = 64
        private const val WIN = 256
        private const val HOP = 128
        private const val BINS = 129
        private const val FRAMES = 4
        private const val HIDDEN = 128

        /** From the weights as they are (the tests). */
        internal fun of(weights: FloatArray) = SileroVad(weights)

        /** null: the weights are not there (the level alone then) */
        fun load(context: Context): SileroVad? = runCatching {
            val bytes = context.assets.open("vad/silero_vad.bin").use { it.readBytes() }
            val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            SileroVad(FloatArray(fb.remaining()).also { fb.get(it) })
        }.getOrNull()
    }

    // the weights' places in w
    private var at = 0
    private fun take(n: Int) = at.also { at += n }
    private val encOut = intArrayOf(128, 64, 64, 128)
    private val encIn = intArrayOf(BINS, 128, 64, 64)
    private val encStride = intArrayOf(1, 2, 2, 1)
    private val encW = IntArray(4)
    private val encB = IntArray(4)
    init { for (i in 0 until 4) { encW[i] = take(encOut[i] * encIn[i] * 3); encB[i] = take(encOut[i]) } }
    private val wih = take(4 * HIDDEN * HIDDEN)
    private val whh = take(4 * HIDDEN * HIDDEN)
    private val bih = take(4 * HIDDEN)
    private val bhh = take(4 * HIDDEN)
    private val dw = take(HIDDEN)
    private val db = take(1)
    init { require(at == w.size) { "silero_vad.bin: ${w.size} floats, $at expected" } }

    private val x = FloatArray(CONTEXT + CHUNK + PAD)
    private val h = FloatArray(HIDDEN)
    private val c = FloatArray(HIDDEN)
    private val gates = FloatArray(4 * HIDDEN)
    private var buf = Array(4) { FloatArray(BINS * FRAMES) }
    /** the periodic Hann window, the FFT's twiddles and bit reversal, its work arrays */
    private val hann = FloatArray(WIN) { (0.5 - 0.5 * cos(2 * PI * it / WIN)).toFloat() }
    private val cosT = FloatArray(WIN / 2) { cos(2 * PI * it / WIN).toFloat() }
    private val sinT = FloatArray(WIN / 2) { sin(2 * PI * it / WIN).toFloat() }
    private val rev = IntArray(WIN) { Integer.reverse(it) ushr (32 - 8) }
    private val re = FloatArray(WIN)
    private val im = FloatArray(WIN)
    /** one output's inputs side by side (im2col): each convolution a row of dot products */
    private val col = FloatArray(BINS * 3)

    /** Before a new recording: no context, no state. */
    fun reset() { x.fill(0f); h.fill(0f); c.fill(0f) }

    /** [chunk]: [CHUNK] samples (-1..1); the probability that they are speech. */
    fun process(chunk: FloatArray): Float {
        // the context (the last 64 of before), the chunk, its end mirrored
        System.arraycopy(x, CHUNK, x, 0, CONTEXT)
        System.arraycopy(chunk, 0, x, CONTEXT, CHUNK)
        val n = CONTEXT + CHUNK
        for (i in 0 until PAD) x[n + i] = x[n - 2 - i]
        // the STFT's magnitudes: BINS x FRAMES
        val mag = buf[0]
        for (f in 0 until FRAMES) {
            val off = f * HOP
            for (k in 0 until WIN) { re[rev[k]] = x[off + k] * hann[k]; im[rev[k]] = 0f }
            var size = 2
            while (size <= WIN) {
                val half = size / 2
                val step = WIN / size
                var start = 0
                while (start < WIN) {
                    for (k in 0 until half) {
                        val c = cosT[k * step]; val sn = sinT[k * step]
                        val a = start + k; val b = a + half
                        val tr = re[b] * c + im[b] * sn
                        val ti = im[b] * c - re[b] * sn
                        re[b] = re[a] - tr; im[b] = im[a] - ti
                        re[a] += tr; im[a] += ti
                    }
                    start += size
                }
                size *= 2
            }
            for (b in 0 until BINS) mag[b * FRAMES + f] = sqrt(re[b] * re[b] + im[b] * im[b])
        }
        // the encoder: for each output step its inputs gathered (zero beyond the edges), then a dot product per channel
        var inp = mag
        var t = FRAMES
        for (l in 0 until 4) {
            val cin = encIn[l]; val cout = encOut[l]; val st = encStride[l]
            val tOut = (t + 2 - 3) / st + 1
            val out = buf[(l + 1) % 4].let { if (it.size < cout * tOut) FloatArray(cout * tOut).also { a -> buf[(l + 1) % 4] = a } else it }
            val n = cin * 3
            for (to in 0 until tOut) {
                for (ci in 0 until cin) for (k in 0 until 3) {
                    val ti = to * st + k - 1
                    col[ci * 3 + k] = if (ti in 0 until t) inp[ci * t + ti] else 0f
                }
                for (o in 0 until cout) {
                    var sum = w[encB[l] + o]
                    val wo = encW[l] + o * n
                    for (q in 0 until n) sum += w[wo + q] * col[q]
                    out[o * tOut + to] = if (sum > 0f) sum else 0f
                }
            }
            inp = out; t = tOut
        }
        // the LSTM cell (gates i, f, g, o) on the one step left
        for (g in 0 until 4 * HIDDEN) {
            var s = w[bih + g] + w[bhh + g]
            val ri = wih + g * HIDDEN
            val rh = whh + g * HIDDEN
            for (k in 0 until HIDDEN) s += w[ri + k] * inp[k] + w[rh + k] * h[k]
            gates[g] = s
        }
        var z = w[db]
        for (k in 0 until HIDDEN) {
            val i = sigmoid(gates[k]); val f = sigmoid(gates[HIDDEN + k])
            val g = tanh(gates[2 * HIDDEN + k]); val o = sigmoid(gates[3 * HIDDEN + k])
            c[k] = f * c[k] + i * g
            h[k] = o * tanh(c[k])
            if (h[k] > 0f) z += w[dw + k] * h[k]
        }
        return sigmoid(z)
    }

    private fun sigmoid(v: Float) = 1f / (1f + exp(-v))
}
