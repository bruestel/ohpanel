/*
 * Ported from TensorFlow Lite Micro's audio frontend (tensorflow/lite/experimental/microfrontend/lib: window, fft,
 * filterbank, noise_reduction, pcan_gain_control, log_scale), Copyright 2018 The TensorFlow Authors, Apache License 2.0;
 * its FFT from KISS FFT (kiss_fft.c, tools/kiss_fftr.c, fixed point 16 bit), Copyright (c) 2003-2010 Mark Borgerding,
 * BSD 3-Clause License. Both in assets/licenses.
 */
package net.bruestel.ohpanel.voice.wake

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln1p
import kotlin.math.pow
import kotlin.math.sin

/**
 * The speech features microWakeWord's models take: 40 channels every 10 ms (a 30 ms window) of 16 kHz 16 bit audio,
 * as the TFLite Micro audio frontend makes them -- with the configuration ESPHome's micro_wake_word and pymicro-features
 * use. Integer arithmetic as in C, step by step (each int16 store wraps as there): the models were trained on these
 * exact numbers, MicroFrontendTest compares with the C original's output.
 */
class MicroFrontend {
    companion object {
        const val RATE = 16000
        const val CHANNELS = 40
        /** samples per feature: 10 ms */
        const val STEP = RATE / 100

        private const val WINDOW_SIZE = RATE * 30 / 1000          // 480
        private const val WINDOW_BITS = 12
        private const val FFT_SIZE = 512
        private const val SPECTRUM = FFT_SIZE / 2 + 1
        private const val FILTERBANK_BITS = 12
        private const val LOWER_HZ = 125f
        private const val UPPER_HZ = 7500f
        private const val NR_BITS = 14
        private const val SMOOTHING_BITS = 10
        private const val PCAN_SNR_BITS = 12
        private const val PCAN_OUTPUT_BITS = 6
        private const val PCAN_GAIN_BITS = 21
        private const val PCAN_STRENGTH = 0.95f
        private const val PCAN_OFFSET = 80f
        private const val WDF_BITS = 32
        private const val LOG_SCALE_SHIFT = 6
        private const val LOG_SCALE_LOG2 = 16
        private const val LOG_SEGMENTS_LOG2 = 7
        private const val LOG_COEFF = 45426L

        private val LOG_LUT = intArrayOf(
            0, 224, 442, 654, 861, 1063, 1259, 1450, 1636, 1817, 1992, 2163,
            2329, 2490, 2646, 2797, 2944, 3087, 3224, 3358, 3487, 3611, 3732, 3848,
            3960, 4068, 4172, 4272, 4368, 4460, 4549, 4633, 4714, 4791, 4864, 4934,
            5001, 5063, 5123, 5178, 5231, 5280, 5326, 5368, 5408, 5444, 5477, 5507,
            5533, 5557, 5578, 5595, 5610, 5622, 5631, 5637, 5640, 5641, 5638, 5633,
            5626, 5615, 5602, 5586, 5568, 5547, 5524, 5498, 5470, 5439, 5406, 5370,
            5332, 5291, 5249, 5203, 5156, 5106, 5054, 5000, 4944, 4885, 4825, 4762,
            4697, 4630, 4561, 4490, 4416, 4341, 4264, 4184, 4103, 4020, 3935, 3848,
            3759, 3668, 3575, 3481, 3384, 3286, 3186, 3084, 2981, 2875, 2768, 2659,
            2549, 2437, 2323, 2207, 2090, 1971, 1851, 1729, 1605, 1480, 1353, 1224,
            1094, 963, 830, 695, 559, 421, 282, 142, 0, 0)

        private fun msb32(n: Int): Int = 32 - Integer.numberOfLeadingZeros(n)
        private fun msb64(n: Long): Int = 64 - java.lang.Long.numberOfLeadingZeros(n)
        private fun s16(x: Int): Int = x.toShort().toInt()
        private fun freqToMel(f: Float): Float = 1127.0f * ln1p((f / 700.0f).toDouble()).toFloat()

        /** The feature (0..~670) as the model's int8 input, as ESPHome scales it: (f * 256) / (25.6 * 26) - 128. */
        fun quantize(v: Int): Byte = (((v * 256) + 333) / 666 - 128).coerceIn(-128, 127).toByte()
    }

    // ---- window
    private val coefficients = IntArray(WINDOW_SIZE).also { c ->
        val arg = PI.toFloat() * 2.0f / WINDOW_SIZE.toFloat()
        for (i in 0 until WINDOW_SIZE) {
            val v = 0.5f - (0.5f * cos((arg * (i + 0.5f)).toDouble()).toFloat())
            c[i] = floor(v * (1 shl WINDOW_BITS) + 0.5f).toInt()
        }
    }
    private val input = IntArray(WINDOW_SIZE)
    private var inputUsed = 0
    private val windowed = IntArray(WINDOW_SIZE)
    private var maxAbs = 0

    // ---- FFT (kiss_fftr of 512 real points: a 256 point complex FFT, radix 4)
    private val ncfft = FFT_SIZE / 2
    private val twR = IntArray(ncfft)
    private val twI = IntArray(ncfft)
    private val superR = IntArray(ncfft / 2)
    private val superI = IntArray(ncfft / 2)
    private val factors: IntArray
    private val fftIn = IntArray(FFT_SIZE)
    private val tmpR = IntArray(ncfft)
    private val tmpI = IntArray(ncfft)
    private val outR = IntArray(SPECTRUM)
    private val outI = IntArray(SPECTRUM)

    // ---- filterbank
    private val startIndex: Int
    private var endIndex = 0
    /** per channel (num_channels + 1): its first frequency and how many */
    private val chanStart = IntArray(CHANNELS + 1)
    private val chanWidth = IntArray(CHANNELS + 1)
    private val weights: Array<IntArray>
    private val unweights: Array<IntArray>
    private val energy = LongArray(SPECTRUM)
    private val work = LongArray(CHANNELS + 1)
    private val signal = LongArray(CHANNELS)     // uint32 values

    // ---- noise reduction, PCAN
    private val evenSmoothing = (0.025f * (1 shl NR_BITS)).toLong()
    private val oddSmoothing = (0.06f * (1 shl NR_BITS)).toLong()
    private val minSignalRemaining = (0.05f * (1 shl NR_BITS)).toLong()
    private val estimate = LongArray(CHANNELS)
    private val gainLut = IntArray(4 * WDF_BITS - 3)
    private val snrShift: Int
    private val correctionBits = msb32(FFT_SIZE) - 1 - (FILTERBANK_BITS / 2)

    init {
        for (i in 0 until ncfft) {
            val phase = -2 * PI * i / ncfft
            twR[i] = floor(.5 + 32767 * cos(phase)).toInt()
            twI[i] = floor(.5 + 32767 * sin(phase)).toInt()
        }
        for (i in 0 until ncfft / 2) {
            val phase = -3.14159265358979323846264338327 * ((i + 1).toDouble() / ncfft + .5)
            superR[i] = floor(.5 + 32767 * cos(phase)).toInt()
            superI[i] = floor(.5 + 32767 * sin(phase)).toInt()
        }
        factors = kfFactor(ncfft)

        // filterbank: center frequencies on the mel scale, each frequency's weight to its channel and the next
        val n1 = CHANNELS + 1
        val melLow = freqToMel(LOWER_HZ)
        val melSpacing = (freqToMel(UPPER_HZ) - melLow) / n1.toFloat()
        val center = FloatArray(n1) { melLow + (melSpacing * (it + 1)) }
        val hzPerSbin = 0.5f * RATE / (SPECTRUM.toFloat() - 1)
        startIndex = (1.5f + LOWER_HZ / hzPerSbin).toInt()
        var freqStart = startIndex
        for (chan in 0 until n1) {
            var f = freqStart
            while (freqToMel(f * hzPerSbin) <= center[chan]) ++f
            chanStart[chan] = freqStart
            chanWidth[chan] = f - freqStart
            freqStart = f
        }
        weights = Array(n1) { IntArray(chanWidth[it]) }
        unweights = Array(n1) { IntArray(chanWidth[it]) }
        for (chan in 0 until n1) {
            val denom = if (chan == 0) melLow else center[chan - 1]
            var f = chanStart[chan]
            for (j in 0 until chanWidth[chan]) {
                val w = (center[chan] - freqToMel(f * hzPerSbin)) / (center[chan] - denom)
                weights[chan][j] = floor(w * (1 shl FILTERBANK_BITS) + 0.5f).toInt()
                unweights[chan][j] = floor((1.0f - w) * (1 shl FILTERBANK_BITS) + 0.5f).toInt()
                f++
            }
            if (f > endIndex) endIndex = f
        }

        // PCAN's gain table
        snrShift = PCAN_GAIN_BITS - correctionBits - PCAN_SNR_BITS
        val inputBits = SMOOTHING_BITS - correctionBits
        fun gain(x: Long): Int {
            val xf = x.toFloat() / (1L shl inputBits).toFloat()
            val g = (1L shl PCAN_GAIN_BITS).toFloat() * (xf + PCAN_OFFSET).toDouble().pow(-PCAN_STRENGTH.toDouble()).toFloat()
            return if (g > 0x7FFF) 0x7FFF else s16((g + 0.5f).toInt())
        }
        gainLut[0] = gain(0)
        gainLut[1] = gain(1)
        for (interval in 2..WDF_BITS) {
            val x0 = 1L shl (interval - 1)
            val x1 = x0 + (x0 shr 1)
            val x2 = if (interval == WDF_BITS) x0 + (x0 - 1) else 2 * x0
            val y0 = gain(x0); val y1 = gain(x1); val y2 = gain(x2)
            val diff1 = y1 - y0
            val diff2 = y2 - y0
            val a1 = 4 * diff1 - diff2
            val a2 = diff2 - a1
            gainLut[4 * interval - 6] = y0
            gainLut[4 * interval - 5] = s16(a1)
            gainLut[4 * interval - 4] = s16(a2)
        }
    }

    /** Back to the start: no audio heard, the noise estimate gone. */
    fun reset() {
        input.fill(0); windowed.fill(0); inputUsed = 0; maxAbs = 0
        work.fill(0); estimate.fill(0)
    }

    /**
     * [n] more samples ([STEP] each time, as ESPHome feeds it): the 40 features (0..65535, ~0..670) into [out] once a
     * window is full -- true then; false while the first window still fills.
     */
    fun process(samples: ShortArray, offset: Int, n: Int, out: IntArray): Boolean {
        val take = minOf(WINDOW_SIZE - inputUsed, n)
        for (i in 0 until take) input[inputUsed + i] = samples[offset + i].toInt()
        inputUsed += take
        if (inputUsed < WINDOW_SIZE) return false
        // window
        var max = 0
        for (i in 0 until WINDOW_SIZE) {
            val v = s16((input[i] * coefficients[i]) shr WINDOW_BITS)
            windowed[i] = v
            val a = s16(-v).let { if (v < 0) it else v }
            if (a > max) max = a
        }
        System.arraycopy(input, STEP, input, 0, WINDOW_SIZE - STEP)
        inputUsed -= STEP
        maxAbs = max

        // FFT, scaled for the most resolution
        val shift = 15 - msb32(maxAbs)
        for (i in 0 until WINDOW_SIZE) fftIn[i] = s16((windowed[i] and 0xFFFF) shl shift)
        for (i in WINDOW_SIZE until FFT_SIZE) fftIn[i] = 0
        kissFftr()

        // energy, channels, their square roots
        for (i in startIndex until endIndex) {
            val e = outR[i] * outR[i] + outI[i] * outI[i]      // uint32 in C, stored as int32
            energy[i] = e.toLong()                               // read back as (uint64)(int32): sign-extended
        }
        var wAcc = 0L
        var uAcc = 0L
        for (chan in 0..CHANNELS) {
            val s = chanStart[chan]
            val w = weights[chan]; val u = unweights[chan]
            for (j in w.indices) {
                wAcc += w[j] * energy[s + j]
                uAcc += u[j] * energy[s + j]
            }
            work[chan] = wAcc
            wAcc = uAcc
            uAcc = 0
        }
        for (i in 0 until CHANNELS) signal[i] = (sqrt64(work[i + 1]) ushr shift) and 0xFFFFFFFFL

        noiseReduction()
        pcan()

        // log
        for (i in 0 until CHANNELS) {
            var v = signal[i]
            v = if (correctionBits < 0) v ushr -correctionBits else (v shl correctionBits) and 0xFFFFFFFFL
            v = if (v > 1) log(v) else 0
            out[i] = if (v < 0xFFFF) v.toInt() else 0xFFFF
        }
        return true
    }

    private fun noiseReduction() {
        for (i in 0 until CHANNELS) {
            val smoothing = if (i and 1 == 0) evenSmoothing else oddSmoothing
            val oneMinus = (1L shl NR_BITS) - smoothing
            val scaledUp = (signal[i] shl SMOOTHING_BITS) and 0xFFFFFFFFL
            var est = ((scaledUp * smoothing + estimate[i] * oneMinus) ushr NR_BITS) and 0xFFFFFFFFL
            estimate[i] = est
            if (est > scaledUp) est = scaledUp
            val floor = ((signal[i] * minSignalRemaining) ushr NR_BITS) and 0xFFFFFFFFL
            val subtracted = (scaledUp - est) ushr SMOOTHING_BITS
            signal[i] = if (subtracted > floor) subtracted else floor
        }
    }

    private fun pcan() {
        for (i in 0 until CHANNELS) {
            val gain = wideDynamic(estimate[i]).toLong() and 0xFFFFFFFFL
            val snr = ((signal[i] * gain) ushr snrShift) and 0xFFFFFFFFL
            signal[i] = if (snr < (2L shl PCAN_SNR_BITS)) ((snr * snr) and 0xFFFFFFFFL) ushr (2 + 2 * PCAN_SNR_BITS - PCAN_OUTPUT_BITS)
            else (snr ushr (PCAN_SNR_BITS - PCAN_OUTPUT_BITS)) - (1L shl PCAN_OUTPUT_BITS)
        }
    }

    private fun wideDynamic(x: Long): Int {
        if (x <= 2) return gainLut[x.toInt()]
        val interval = msb32(x.toInt())
        val base = 4 * interval - 6
        val frac = s16((if (interval < 11) (x shl (11 - interval)) else (x ushr (interval - 11))).toInt() and 0x3FF)
        var result = (gainLut[base + 2] * frac) shr 5
        result += gainLut[base + 1] shl 5
        result *= frac
        result = (result + (1 shl 14)) shr 15
        result += gainLut[base]
        return s16(result)
    }

    private fun log(x: Long): Long {
        val integer = msb32(x.toInt()) - 1
        // Log2FractionPart
        var frac = (x - (1L shl integer)).toInt()
        frac = if (integer < LOG_SCALE_LOG2) frac shl (LOG_SCALE_LOG2 - integer) else frac shr (integer - LOG_SCALE_LOG2)
        val baseSeg = frac ushr (LOG_SCALE_LOG2 - LOG_SEGMENTS_LOG2)
        val segUnit = (1 shl LOG_SCALE_LOG2) shr LOG_SEGMENTS_LOG2
        val c0 = LOG_LUT[baseSeg]
        val c1 = LOG_LUT[baseSeg + 1]
        val relPos = ((c1 - c0) * (frac - segUnit * baseSeg)) shr LOG_SCALE_LOG2
        val fraction = (frac + c0 + relPos).toLong() and 0xFFFFFFFFL
        val log2 = ((integer.toLong() shl LOG_SCALE_LOG2) + fraction) and 0xFFFFFFFFL
        val round = (1L shl LOG_SCALE_LOG2) / 2
        val loge = ((LOG_COEFF * log2 + round) ushr LOG_SCALE_LOG2) and 0xFFFFFFFFL
        return ((((loge shl LOG_SCALE_SHIFT) and 0xFFFFFFFFL) + round) and 0xFFFFFFFFL) ushr LOG_SCALE_LOG2
    }

    private fun sqrt32(n: Long): Long {
        if (n == 0L) return 0
        var num = n
        var res = 0L
        var maxBit = 32 - msb32(num.toInt())
        maxBit = maxBit or 1
        var bit = 1L shl (31 - maxBit)
        var it = (31 - maxBit) / 2 + 1
        while (it-- > 0) {
            if (num >= res + bit) { num -= res + bit; res = (res ushr 1) + bit } else res = res ushr 1
            bit = bit ushr 2
        }
        if (num > res && res != 0xFFFFL) ++res
        return res and 0xFFFF
    }

    /** uint64 in a Long (compared unsigned) */
    private fun sqrt64(n: Long): Long {
        if (n ushr 32 == 0L) return sqrt32(n)
        var num = n
        var res = 0L
        var maxBit = 64 - msb64(num)
        maxBit = maxBit or 1
        var bit = 1L shl (63 - maxBit)
        var it = (63 - maxBit) / 2 + 1
        while (it-- > 0) {
            if (java.lang.Long.compareUnsigned(num, res + bit) >= 0) { num -= res + bit; res = (res ushr 1) + bit } else res = res ushr 1
            bit = bit ushr 2
        }
        if (java.lang.Long.compareUnsigned(num, res) > 0 && res != 0xFFFFFFFFL) ++res
        return res and 0xFFFFFFFFL
    }

    // ---- KISS FFT, fixed point 16 bit
    private fun kfFactor(n0: Int): IntArray {
        val out = ArrayList<Int>()
        var n = n0
        var p = 4
        val floorSqrt = floor(kotlin.math.sqrt(n.toDouble()))
        do {
            while (n % p != 0) {
                p = when (p) { 4 -> 2; 2 -> 3; else -> p + 2 }
                if (p > floorSqrt) p = n
            }
            n /= p
            out += p; out += n
        } while (n > 1)
        return out.toIntArray()
    }

    private fun sround(x: Int): Int = s16((x + (1 shl 14)) shr 15)
    private fun divScalar(x: Int, k: Int): Int = sround(x * (32767 / k))

    private fun kissFftr() {
        // the 512 reals as 256 complex (even: real, odd: imaginary)
        val fr = IntArray(ncfft) { fftIn[2 * it] }
        val fi = IntArray(ncfft) { fftIn[2 * it + 1] }
        kfWork(0, fr, fi, 0, 1, 0)
        var tdcR = divScalar(tmpR[0], 2)
        var tdcI = divScalar(tmpI[0], 2)
        outR[0] = s16(tdcR + tdcI)
        outR[ncfft] = s16(tdcR - tdcI)
        outI[0] = 0; outI[ncfft] = 0
        for (k in 1..ncfft / 2) {
            val fpkR = divScalar(tmpR[k], 2); val fpkI = divScalar(tmpI[k], 2)
            val fpnkR = divScalar(tmpR[ncfft - k], 2); val fpnkI = divScalar(s16(-tmpI[ncfft - k]), 2)
            val f1kR = s16(fpkR + fpnkR); val f1kI = s16(fpkI + fpnkI)
            val f2kR = s16(fpkR - fpnkR); val f2kI = s16(fpkI - fpnkI)
            val twR = sround(f2kR * superR[k - 1] - f2kI * superI[k - 1])
            val twI = sround(f2kR * superI[k - 1] + f2kI * superR[k - 1])
            outR[k] = s16((f1kR + twR) shr 1)
            outI[k] = s16((f1kI + twI) shr 1)
            outR[ncfft - k] = s16((f1kR - twR) shr 1)
            outI[ncfft - k] = s16((twI - f1kI) shr 1)
        }
    }

    /** kf_work: the output at [out] in tmp, the input from [fr]/[fi] at [f] with [fstride]; [fi0] the factor index. */
    private fun kfWork(out: Int, fr: IntArray, fi: IntArray, f0: Int, fstride: Int, fi0: Int) {
        val p = factors[fi0]
        val m = factors[fi0 + 1]
        var o = out
        var f = f0
        val end = out + p * m
        if (m == 1) {
            do { tmpR[o] = fr[f]; tmpI[o] = fi[f]; f += fstride } while (++o != end)
        } else {
            do { kfWork(o, fr, fi, f, fstride * p, fi0 + 2); f += fstride; o += m } while (o != end)
        }
        when (p) {
            4 -> bfly4(out, fstride, m)
            2 -> bfly2(out, fstride, m)
            else -> error("radix $p")
        }
    }

    private fun bfly2(out: Int, fstride: Int, m: Int) {
        var a = out; var b = out + m; var tw = 0
        repeat(m) {
            tmpR[a] = divScalar(tmpR[a], 2); tmpI[a] = divScalar(tmpI[a], 2)
            tmpR[b] = divScalar(tmpR[b], 2); tmpI[b] = divScalar(tmpI[b], 2)
            val tR = sround(tmpR[b] * twR[tw] - tmpI[b] * twI[tw])
            val tI = sround(tmpR[b] * twI[tw] + tmpI[b] * twR[tw])
            tw += fstride
            tmpR[b] = s16(tmpR[a] - tR); tmpI[b] = s16(tmpI[a] - tI)
            tmpR[a] = s16(tmpR[a] + tR); tmpI[a] = s16(tmpI[a] + tI)
            a++; b++
        }
    }

    private fun bfly4(out: Int, fstride: Int, m: Int) {
        var t1 = 0; var t2 = 0; var t3 = 0
        for (k in 0 until m) {
            val i0 = out + k; val i1 = i0 + m; val i2 = i0 + 2 * m; val i3 = i0 + 3 * m
            for (i in intArrayOf(i0, i1, i2, i3)) { tmpR[i] = divScalar(tmpR[i], 4); tmpI[i] = divScalar(tmpI[i], 4) }
            val s0R = sround(tmpR[i1] * twR[t1] - tmpI[i1] * twI[t1]); val s0I = sround(tmpR[i1] * twI[t1] + tmpI[i1] * twR[t1])
            val s1R = sround(tmpR[i2] * twR[t2] - tmpI[i2] * twI[t2]); val s1I = sround(tmpR[i2] * twI[t2] + tmpI[i2] * twR[t2])
            val s2R = sround(tmpR[i3] * twR[t3] - tmpI[i3] * twI[t3]); val s2I = sround(tmpR[i3] * twI[t3] + tmpI[i3] * twR[t3])
            val s5R = s16(tmpR[i0] - s1R); val s5I = s16(tmpI[i0] - s1I)
            tmpR[i0] = s16(tmpR[i0] + s1R); tmpI[i0] = s16(tmpI[i0] + s1I)
            val s3R = s16(s0R + s2R); val s3I = s16(s0I + s2I)
            val s4R = s16(s0R - s2R); val s4I = s16(s0I - s2I)
            tmpR[i2] = s16(tmpR[i0] - s3R); tmpI[i2] = s16(tmpI[i0] - s3I)
            t1 += fstride; t2 += fstride * 2; t3 += fstride * 3
            tmpR[i0] = s16(tmpR[i0] + s3R); tmpI[i0] = s16(tmpI[i0] + s3I)
            tmpR[i1] = s16(s5R + s4I); tmpI[i1] = s16(s5I - s4R)
            tmpR[i3] = s16(s5R - s4I); tmpI[i3] = s16(s5I + s4R)
        }
    }
}
