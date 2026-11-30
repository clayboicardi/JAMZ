package org.akanework.gramophone

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.preference.PreferenceManager
import org.robolectric.RuntimeEnvironment
import org.akanework.gramophone.logic.utils.BandConfig
import org.akanework.gramophone.logic.utils.EqConfig
import org.akanework.gramophone.logic.utils.FilterType
import org.akanework.gramophone.logic.utils.ParametricEqProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
class ParametricEqProcessorTest {

    private fun config(vararg bands: BandConfig, enabled: Boolean = true, preampDb: Float = 0f) =
        EqConfig(enabled = enabled, preampDb = preampDb, bands = bands.toList())

    private fun peak(freq: Float, gainDb: Float, q: Float = 1.41f) =
        BandConfig(enabled = true, filterType = FilterType.PEAKING, frequencyHz = freq,
            gainDb = gainDb, q = q)

    private fun sine(freq: Double, sampleRate: Int, frames: Int, channels: Int, amp: Double = 0.1) =
        FloatArray(frames * channels) { i ->
            (amp * sin(2 * PI * freq * (i / channels) / sampleRate)).toFloat()
        }

    private fun floatBuffer(samples: FloatArray): ByteBuffer =
        ByteBuffer.allocateDirect(samples.size * 4).order(ByteOrder.nativeOrder()).apply {
            samples.forEach { putFloat(it) }
            flip()
        }

    private fun int16Buffer(samples: FloatArray): ByteBuffer =
        ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder()).apply {
            samples.forEach { putShort((it * 32767f).toInt().toShort()) }
            flip()
        }

    private fun process(p: ParametricEqProcessor, input: ByteBuffer): FloatArray {
        p.queueInput(input)
        val out = p.output.order(ByteOrder.nativeOrder())
        return FloatArray(out.remaining() / 4) { out.getFloat() }
    }

    private fun rms(x: FloatArray, from: Int = x.size / 2): Double {
        var s = 0.0
        for (i in from until x.size) s += x[i].toDouble() * x[i]
        return sqrt(s / (x.size - from))
    }

    private fun gainDbAt(p: ParametricEqProcessor, freq: Double, sampleRate: Int): Double {
        val input = sine(freq, sampleRate, sampleRate / 2, 2)
        val out = process(p, floatBuffer(input))
        return 20 * log10(rms(out) / rms(input))
    }

    private fun configureAndFlush(p: ParametricEqProcessor, sampleRate: Int, encoding: Int) {
        p.configure(AudioProcessor.AudioFormat(sampleRate, 2, encoding))
        p.flush(AudioProcessor.StreamMetadata(0))
    }

    @Test
    fun centerGainIsCorrectAfterSampleRateChange() {
        val p = ParametricEqProcessor()
        p.updateConfig(config(peak(1000f, 12f)))
        configureAndFlush(p, 44100, C.ENCODING_PCM_FLOAT)
        assertEquals(12.0, gainDbAt(p, 1000.0, 44100), 0.5)

        // Next track is hi-res: the band must still sit at 1 kHz, not 1 kHz * 96/44.1.
        configureAndFlush(p, 96000, C.ENCODING_PCM_FLOAT)
        assertEquals(12.0, gainDbAt(p, 1000.0, 96000), 0.5)
    }

    @Test
    fun drainingOldIntStreamAfterReconfiguringForFloatDoesNotCorrupt() {
        val p = ParametricEqProcessor()
        p.updateConfig(config(peak(1000f, 6f)))
        configureAndFlush(p, 44100, C.ENCODING_PCM_16BIT)
        val input = sine(440.0, 44100, 4096, 2)
        process(p, int16Buffer(input))

        // DefaultAudioSink configures the next (float) stream before draining the old one.
        p.configure(AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_FLOAT))
        val drained = process(p, int16Buffer(input))
        assertEquals(input.size, drained.size)
        assertTrue(drained.all { it.isFinite() && kotlin.math.abs(it) < 1f })

        p.flush(AudioProcessor.StreamMetadata(0))
        val out = process(p, floatBuffer(input))
        assertEquals(input.size, out.size)
    }

    @Test
    fun configSurvivesReset() {
        val p = ParametricEqProcessor()
        p.updateConfig(config(peak(1000f, 12f)))
        configureAndFlush(p, 48000, C.ENCODING_PCM_FLOAT)
        p.reset()
        configureAndFlush(p, 48000, C.ENCODING_PCM_FLOAT)
        assertEquals(12.0, gainDbAt(p, 1000.0, 48000), 0.5)
    }

    @Test
    fun bandsAboveNyquistAreBypassedInsteadOfBlowingUp() {
        val p = ParametricEqProcessor()
        // 22.05 kHz file with a 31-band style config reaching 20 kHz
        p.updateConfig(config(peak(16000f, 12f), peak(20000f, 12f)))
        configureAndFlush(p, 22050, C.ENCODING_PCM_FLOAT)
        assertEquals(0.0, gainDbAt(p, 1000.0, 22050), 0.5)
    }

    @Test
    fun disabledEqIsBitExactPassthrough() {
        val p = ParametricEqProcessor()
        p.updateConfig(config(peak(1000f, 12f), enabled = false))
        configureAndFlush(p, 44100, C.ENCODING_PCM_FLOAT)
        val input = sine(1000.0, 44100, 2048, 2)
        val out = process(p, floatBuffer(input))
        assertTrue(input.contentEquals(out))
    }

    @Test
    fun presetSwitchCrossfadesToNewResponse() {
        val p = ParametricEqProcessor()
        val freqs = floatArrayOf(250f, 500f, 1000f, 2000f, 4000f)
        p.updateConfig(config(*Array(5) { peak(freqs[it], 6f) }))
        configureAndFlush(p, 48000, C.ENCODING_PCM_FLOAT)
        val boost = gainDbAt(p, 1000.0, 48000)
        assertTrue("boost was $boost", boost > 6.0)
        // >3 bands change: crossfade path, then the new response must be in effect. RBJ peaking
        // cut with the same Q is the exact inverse of the boost, so the gain must flip sign.
        p.updateConfig(config(*Array(5) { peak(freqs[it], -6f) }))
        val input = sine(1000.0, 48000, 24000, 2)
        val out = process(p, floatBuffer(input))
        assertTrue(out.all { it.isFinite() })
        assertEquals(-boost, 20 * log10(rms(out) / rms(input)), 0.5)
    }

    @Test
    fun savedAdvancedEqIsAppliedOnStartupOnlyInParametricMode() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        config(peak(1000f, 12f)).saveToPrefs(prefs)

        prefs.edit().putString("eq_mode", "simple").commit()
        val simple = ParametricEqProcessor().apply { loadSavedConfig(context) }
        configureAndFlush(simple, 48000, C.ENCODING_PCM_FLOAT)
        assertEquals(0.0, gainDbAt(simple, 1000.0, 48000), 0.1)

        prefs.edit().putString("eq_mode", "parametric").commit()
        val parametric = ParametricEqProcessor().apply { loadSavedConfig(context) }
        configureAndFlush(parametric, 48000, C.ENCODING_PCM_FLOAT)
        assertEquals(12.0, gainDbAt(parametric, 1000.0, 48000), 0.5)
    }

    @Test
    fun zeroGainBandsAreIdentity() {
        val p = ParametricEqProcessor()
        p.updateConfig(config(*Array(31) { peak(20f * (it + 1), 0f) }))
        configureAndFlush(p, 44100, C.ENCODING_PCM_FLOAT)
        val input = sine(1000.0, 44100, 2048, 2)
        val out = process(p, floatBuffer(input))
        assertTrue(input.contentEquals(out))
    }
}
