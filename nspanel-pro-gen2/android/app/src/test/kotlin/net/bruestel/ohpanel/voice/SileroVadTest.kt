package net.bruestel.ohpanel.voice

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** SileroVad against Silero's own ONNX model: the same chunks, the probabilities onnxruntime gave (silero_ref.bin). */
class SileroVadTest {
    private fun floats(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { fb -> FloatArray(fb.remaining()).also { fb.get(it) } }

    @Test
    fun sameAsOnnx() {
        val vad = SileroVad.of(floats(File("src/main/assets/vad/silero_vad.bin").readBytes()))
        val ref = floats(javaClass.classLoader!!.getResource("silero_ref.bin")!!.readBytes())
        val n = ref[0].toInt()
        val sig = ref.copyOfRange(1, 1 + n * SileroVad.CHUNK)
        val want = ref.copyOfRange(1 + n * SileroVad.CHUNK, 1 + n * SileroVad.CHUNK + n)
        val started = System.nanoTime()
        for (k in 0 until n) {
            val p = vad.process(sig.copyOfRange(k * SileroVad.CHUNK, (k + 1) * SileroVad.CHUNK))
            assertEquals("chunk $k", want[k], p, 1e-4f)
        }
        println("silero: ${(System.nanoTime() - started) / 1000 / n} µs a chunk (JVM)")
    }
}
