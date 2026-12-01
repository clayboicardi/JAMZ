package org.akanework.gramophone.logic.utils

import android.content.Context
import androidx.media3.common.C
import androidx.preference.PreferenceManager
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.Log
import androidx.media3.exoplayer.audio.ToFloatPcmAudioProcessor
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Media3 BaseAudioProcessor that chains up to 31 biquad filters for parametric EQ.
 * - Always outputs ENCODING_PCM_FLOAT (converting int PCM with ToFloatPcmAudioProcessor)
 * - Thread-safe config handoff from the UI via AtomicReference
 * - Format-dependent state is only switched in onFlush(): DefaultAudioSink configures processors
 *   for the next stream *before* draining the old one through them, so onConfigure() must not
 *   touch anything queueInput() uses.
 */
class ParametricEqProcessor : BaseAudioProcessor() {

    companion object {
        private const val TAG = "ParametricEQ"

        /** Bands at or above this fraction of the sample rate are bypassed (unstable/aliased). */
        private const val MAX_FREQ_FRACTION_OF_SAMPLE_RATE = 0.49f

        /** Singleton for UI access. Set by GramophoneRenderFactory, cleared on release. */
        @Volatile
        var instance: ParametricEqProcessor? = null
            private set

        fun setInstance(p: ParametricEqProcessor?) {
            instance = p
        }
    }

    private val toFloatPcmAudioProcessor = ToFloatPcmAudioProcessor()

    // Thread-safe config handoff: UI thread sets, audio thread reads
    private val pendingConfig = AtomicReference<EqConfig?>(null)

    // Active state (only accessed on audio thread)
    /** Whether the *active* input (since last flush) is float; snapshot, see class docs. */
    private var inputIsFloat = true
    /** One filter per configured band (kept so edits don't reset state). */
    private var bandFilters: Array<BiquadFilter> = emptyArray()
    private var bandActive = BooleanArray(0)
    /** Filters that actually change the signal, in band order (subset of [bandFilters]). */
    private var filters: Array<BiquadFilter> = emptyArray()
    private var eqEnabled = false
    private var preampLinear = 1f
    private var currentSampleRate = 0
    private var currentChannelCount = 0
    private var currentConfig: EqConfig? = null

    // Crossfade state for smooth preset transitions
    private var oldFilters: Array<BiquadFilter> = emptyArray()
    private var oldPreampLinear = 1f
    private var crossfadeFramesRemaining = 0
    private var crossfadeTotalFrames = 0
    private var isCrossfading = false

    /**
     * Called from UI thread to update the EQ configuration.
     * The audio thread picks this up at the start of the next queueInput() call.
     */
    fun updateConfig(config: EqConfig) {
        pendingConfig.set(config)
    }

    /**
     * Apply the persisted Advanced EQ (if that mode is selected). Without this the parametric EQ
     * stayed off after every service/process restart until ParametricEqActivity was reopened.
     */
    fun loadSavedConfig(context: Context) {
        // Must be the application context: this runs on the main thread while the playback service
        // is created, and every other Context looks up the prefs directory on disk the first time
        // (a StrictMode violation whose dialog stalls service start into an ANR in debug builds).
        // The application context already has these prefs open (GramophoneApplication.onCreate).
        val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        if (prefs.getString(EqConfig.PREF_EQ_MODE, EqConfig.EQ_MODE_SIMPLE) ==
            EqConfig.EQ_MODE_PARAMETRIC
        ) {
            updateConfig(EqConfig.loadFromPrefs(prefs))
        }
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        // Only validate/prepare here; the new format takes effect in onFlush().
        try {
            toFloatPcmAudioProcessor.configure(inputAudioFormat)
        } catch (e: AudioProcessor.UnhandledAudioFormatException) {
            // e.g. 8-bit PCM: pass through untouched rather than failing playback
            Log.w(TAG, "unsupported input $inputAudioFormat, bypassing EQ")
            return AudioProcessor.AudioFormat.NOT_SET
        }
        // Always output float — keeps format consistent regardless of EQ enabled state
        return AudioProcessor.AudioFormat(
            inputAudioFormat.sampleRate,
            inputAudioFormat.channelCount,
            C.ENCODING_PCM_FLOAT
        )
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        // Check for pending config from UI thread
        checkPendingConfig()

        val frameCount = inputBuffer.remaining() / inputAudioFormat.bytesPerFrame
        val outputBuffer = replaceOutputBuffer(frameCount * outputAudioFormat.bytesPerFrame)

        if (inputBuffer.hasRemaining()) {
            // Convert to float if needed
            val floatInput: ByteBuffer
            if (!inputIsFloat) {
                toFloatPcmAudioProcessor.queueInput(inputBuffer)
                floatInput = toFloatPcmAudioProcessor.output
            } else {
                floatInput = inputBuffer
            }

            val channelCount = outputAudioFormat.channelCount

            if (eqEnabled) {
                var frame = 0
                if (isCrossfading) {
                    // Crossfade: process through both old and new filter chains
                    while (frame < frameCount && crossfadeFramesRemaining > 0) {
                        // Cos/sin crossfade for energy preservation
                        val t = 1.0f - (crossfadeFramesRemaining.toFloat() / crossfadeTotalFrames)
                        val fadeIn = sin(t * Math.PI.toFloat() / 2f)
                        val fadeOut = cos(t * Math.PI.toFloat() / 2f)
                        for (ch in 0 until channelCount) {
                            val inputSample = floatInput.getFloat()
                            var oldSample = inputSample * oldPreampLinear
                            for (f in oldFilters) oldSample = f.processSample(ch, oldSample)
                            var newSample = inputSample * preampLinear
                            for (f in filters) newSample = f.processSample(ch, newSample)
                            outputBuffer.putFloat(oldSample * fadeOut + newSample * fadeIn)
                        }
                        crossfadeFramesRemaining--
                        frame++
                    }
                    if (crossfadeFramesRemaining <= 0) {
                        isCrossfading = false
                        oldFilters = emptyArray()
                    }
                }
                // Normal processing through biquad cascade (rest of the buffer)
                while (frame < frameCount) {
                    for (ch in 0 until channelCount) {
                        var sample = floatInput.getFloat() * preampLinear
                        for (f in filters) sample = f.processSample(ch, sample)
                        outputBuffer.putFloat(sample)
                    }
                    frame++
                }
            } else {
                // Pass-through: just copy float samples unchanged
                outputBuffer.put(floatInput)
            }

            floatInput.position(floatInput.limit())
            inputBuffer.position(inputBuffer.limit())
        }

        outputBuffer.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        toFloatPcmAudioProcessor.flush(streamMetadata)
        // inputAudioFormat/outputAudioFormat now describe the new stream.
        inputIsFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val config = pendingConfig.getAndSet(null) ?: currentConfig
        if (config != null) {
            // Rebuilds coefficients if the sample rate / channel count changed.
            applyConfig(config, allowCrossfade = false)
        }
        // Clear all filter state to prevent artifacts on seek/track change
        for (filter in filters) {
            filter.clearState()
        }
        isCrossfading = false
        oldFilters = emptyArray()
    }

    override fun onReset() {
        toFloatPcmAudioProcessor.reset()
        filters = emptyArray()
        bandFilters = emptyArray()
        bandActive = BooleanArray(0)
        oldFilters = emptyArray()
        inputIsFloat = true
        eqEnabled = false
        preampLinear = 1f
        oldPreampLinear = 1f
        currentSampleRate = 0
        currentChannelCount = 0
        // keep the last config: reset() is followed by configure()/flush() for the next stream
        pendingConfig.compareAndSet(null, currentConfig)
        currentConfig = null
        isCrossfading = false
        crossfadeFramesRemaining = 0
    }

    /**
     * Check for a pending config from the UI thread and apply it.
     * Called at the start of queueInput() on the audio thread.
     */
    private fun checkPendingConfig() {
        pendingConfig.getAndSet(null)?.let { config ->
            applyConfig(config, allowCrossfade = true)
        }
    }

    /**
     * Apply a new EQ configuration for the active output format. Only called on the audio thread.
     * Uses crossfade when many bands change at once (preset switch) to prevent clicks.
     */
    private fun applyConfig(config: EqConfig, allowCrossfade: Boolean) {
        val oldConfig = currentConfig
        val sampleRate = outputAudioFormat.sampleRate.takeIf { it > 0 } ?: 44100
        val channelCount = outputAudioFormat.channelCount.takeIf { it > 0 } ?: 2
        val formatChanged = sampleRate != currentSampleRate || channelCount != currentChannelCount
        currentConfig = config
        eqEnabled = config.enabled

        // Count how many bands changed (to decide if crossfade is needed)
        val changedBandCount = if (oldConfig != null) {
            config.bands.indices.count { i ->
                i >= oldConfig.bands.size || config.bands[i] != oldConfig.bands[i]
            }
        } else 0
        val needsCrossfade = allowCrossfade && !formatChanged && changedBandCount > 3 &&
                filters.isNotEmpty() && oldConfig?.enabled == true && config.enabled

        val maxChannels = channelCount.coerceAtLeast(8)
        if (needsCrossfade) {
            // Snapshot the old chain (coefficients + state) to keep it running for the crossfade
            oldPreampLinear = preampLinear
            oldFilters = Array(filters.size) { i ->
                BiquadFilter(maxChannels = maxChannels).also { it.copyFrom(filters[i]) }
            }
        }

        preampLinear = 10f.pow(config.preampDb / 20f)
        currentSampleRate = sampleRate
        currentChannelCount = channelCount

        // One filter object per band so a band keeps its state while being edited; only bands
        // that change the signal are processed: skip disabled ones, 0 dB peaking/shelves (exactly
        // identity) and anything at/above Nyquist (would be unstable). Saves most of the per-sample
        // work for typical configs and keeps low sample rate files from blowing up.
        if (formatChanged || bandFilters.size != config.bands.size) {
            bandFilters = Array(config.bands.size) { BiquadFilter(maxChannels = maxChannels) }
            bandActive = BooleanArray(config.bands.size)
        }
        val maxFreq = sampleRate * MAX_FREQ_FRACTION_OF_SAMPLE_RATE
        val active = ArrayList<BiquadFilter>(config.bands.size)
        for (i in config.bands.indices) {
            val band = config.bands[i]
            val isActive = band.enabled && band.frequencyHz > 0f && band.frequencyHz < maxFreq &&
                    band.q > 0f && !(band.gainDb == 0f && (band.filterType == FilterType.PEAKING ||
                    band.filterType == FilterType.LOW_SHELF ||
                    band.filterType == FilterType.HIGH_SHELF))
            if (isActive) {
                val filter = bandFilters[i]
                filter.configure(
                    type = band.filterType.toBiquadType(),
                    sampleRate = sampleRate,
                    frequencyHz = band.frequencyHz,
                    gainDb = band.gainDb,
                    q = band.q
                )
                // State left over from before the band was bypassed is stale
                if (!bandActive[i] || needsCrossfade) filter.clearState()
                active.add(filter)
            }
            bandActive[i] = isActive
        }
        filters = active.toTypedArray()

        if (needsCrossfade) {
            // ~10ms crossfade at current sample rate
            crossfadeTotalFrames = (sampleRate * 0.01).toInt().coerceIn(128, 2048)
            crossfadeFramesRemaining = crossfadeTotalFrames
            isCrossfading = true
        } else {
            isCrossfading = false
            oldFilters = emptyArray()
        }

        Log.d(TAG, "Config applied: enabled=$eqEnabled, preamp=${config.preampDb}dB, " +
                "bands=${config.bands.size} (active ${active.size}), sampleRate=$sampleRate, " +
                "crossfade=$needsCrossfade")
    }
}
