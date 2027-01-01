package com.example.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import org.json.JSONObject
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Universal, zero-offload-bypass Media3 PCM [AudioProcessor] for [InlineExoPlayerController].
 *
 * Runs RBJ biquad EQ filters (Low-Shelf, Peaking, High-Shelf, High-Pass), an optional peak dynamic
 * compressor (for Night/Voice clarity), an optional bidirectional RMS Auto-Leveler (AGC) with a
 * silence gate and ~16 ms look-ahead peak limiter ("Stable Volume"), makeup gain, and a soft-knee
 * brickwall limiter directly on decoded PCM samples inside ExoPlayer's
 * [androidx.media3.exoplayer.audio.DefaultAudioSink].
 *
 * Because processing occurs inside Media3's software audio pipeline before Android's AudioTrack,
 * custom tones sound crisp and 100% consistent across every device, OEM audio HAL (Dolby,
 * SoundAlive, Histen), and Bluetooth headset—with zero sessionId loss on track/codec switches.
 */
@OptIn(UnstableApi::class)
class InlineAudioDspProcessor : BaseAudioProcessor() {

    enum class FilterType { LOW_SHELF, PEAKING, HIGH_SHELF, HIGH_PASS }

    data class BandSpec(
        val freqHz: Double,
        val gainDb: Double,
        val q: Double = 1.0,
        val type: FilterType = FilterType.PEAKING
    )

    data class DspConfig(
        val enabled: Boolean = false,
        val bands: List<BandSpec> = emptyList(),
        val gainDb: Double = 0.0,
        val compressorEnabled: Boolean = false,
        val compThresholdDb: Double = -22.0,
        val compRatio: Double = 3.2,
        val autoLevelerEnabled: Boolean = false,
        val targetRmsDb: Double = DEFAULT_TARGET_RMS_DB,
        val maxBoostDb: Double = DEFAULT_MAX_BOOST_DB,
        val maxCutDb: Double = DEFAULT_MAX_CUT_DB,
        val gateThresholdDb: Double = DEFAULT_GATE_THRESHOLD_DB
    )

    internal class BiquadCoeffs(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double
    )

    internal class CompiledChain(
        val config: DspConfig,
        val sampleRate: Int,
        val channelCount: Int,
        val enabled: Boolean,
        val bands: Array<BiquadCoeffs>,
        val linearGain: Double,
        val compressorEnabled: Boolean,
        val compThresholdDb: Double,
        val compThresholdLinear: Double,
        val compNegSlope: Double,
        val compRatio: Double,
        val attackCoeff: Double,
        val releaseCoeff: Double,
        val autoLevelerEnabled: Boolean,
        val targetRmsDb: Double,
        val maxBoostDb: Double,
        val maxCutDb: Double,
        val gateThresholdDb: Double,
        val agcEnergyAttackCoeff: Double,
        val agcEnergyReleaseCoeff: Double,
        val agcRiseCoeff: Double,
        val agcFallCoeff: Double,
        val agcGateRelaxCoeff: Double,
        val lookAheadFrames: Int,
        val limiterAttackCoeff: Double,
        val limiterReleaseCoeff: Double
    ) {
        // Direct Form II Transposed state arrays: [bandIndex][channelIndex]
        val z1 = Array(bands.size) { DoubleArray(channelCount) }
        val z2 = Array(bands.size) { DoubleArray(channelCount) }
        // Reused per-frame scratch buffers to eliminate per-queueInput heap allocations on the audio thread
        val frameSamples = DoubleArray(channelCount)
        val outSamples = DoubleArray(channelCount)
        var envLevel: Double = 0.0

        // True RMS AGC state
        var agcMeanSquare: Double = 0.0
        var agcGainDb: Double = 0.0

        // Fixed look-ahead delay line (allocated once only when autoLeveler is enabled)
        val delayLines: Array<DoubleArray>? =
            if (autoLevelerEnabled && lookAheadFrames > 0) {
                Array(channelCount) { DoubleArray(lookAheadFrames) }
            } else {
                null
            }
        var delayIndex: Int = 0
        var limiterGain: Double = 1.0
        var limiterHoldRemaining: Int = 0
    }

    @Volatile
    private var activeConfig: DspConfig = DspConfig(enabled = false)

    private var compiledChain: CompiledChain? = null

    fun setPreset(presetName: String?) {
        activeConfig = configForPreset(presetName)
    }

    fun setCustomDspJson(rawJson: String?): Boolean {
        val text = rawJson?.trim().orEmpty()
        if (text.isEmpty()) {
            activeConfig = DspConfig(enabled = false)
            return true
        }
        return try {
            val obj = JSONObject(text)
            val enabled = obj.optBoolean("enabled", true)
            if (!enabled) {
                activeConfig = DspConfig(enabled = false)
                return true
            }

            val parsedBands = mutableListOf<BandSpec>()
            val freqBands = obj.optJSONArray("bands")
            val bandGainsMb = obj.optJSONArray("bandGainsMb")

            if (freqBands != null) {
                for (i in 0 until freqBands.length()) {
                    val b = freqBands.optJSONObject(i) ?: continue
                    val freqHz = b.optDouble("freqHz", 1000.0).takeIf { it.isFinite() }?.coerceIn(25.0, 18000.0) ?: 1000.0
                    val rawGainDb = when {
                        b.has("gainDb") -> b.optDouble("gainDb", 0.0)
                        b.has("gainMb") -> b.optDouble("gainMb", 0.0) / 100.0
                        else -> 0.0
                    }
                    val gainDb = rawGainDb.takeIf { it.isFinite() }?.coerceIn(-15.0, 15.0) ?: 0.0
                    val q = b.optDouble("q", 1.0).takeIf { it.isFinite() }?.coerceIn(0.3, 8.0) ?: 1.0
                    val type = when (b.optString("type", "").trim().lowercase(Locale.US)) {
                        "lowshelf", "low_shelf", "bass" -> FilterType.LOW_SHELF
                        "highshelf", "high_shelf", "treble" -> FilterType.HIGH_SHELF
                        "highpass", "high_pass", "hpf" -> FilterType.HIGH_PASS
                        else -> FilterType.PEAKING
                    }
                    if (type == FilterType.HIGH_PASS || abs(gainDb) >= 0.05) {
                        parsedBands.add(
                            BandSpec(
                                freqHz = freqHz,
                                gainDb = if (type == FilterType.HIGH_PASS) 0.0 else gainDb,
                                q = q,
                                type = type
                            )
                        )
                    }
                }
            } else if (bandGainsMb != null) {
                // Map legacy 5-band millibel arrays to crisp standard center frequencies
                val centers = doubleArrayOf(60.0, 230.0, 910.0, 3600.0, 14000.0)
                val count = minOf(bandGainsMb.length(), centers.size)
                for (i in 0 until count) {
                    val gainDb = (bandGainsMb.optDouble(i, 0.0) / 100.0).takeIf { it.isFinite() }?.coerceIn(-15.0, 15.0) ?: 0.0
                    if (abs(gainDb) >= 0.05) {
                        val type = when (i) {
                            0 -> FilterType.LOW_SHELF
                            count - 1 -> FilterType.HIGH_SHELF
                            else -> FilterType.PEAKING
                        }
                        parsedBands.add(BandSpec(centers[i], gainDb, 1.0, type))
                    }
                }
            }

            val rawLoudness = when {
                obj.has("loudnessDb") -> obj.optDouble("loudnessDb", 0.0)
                obj.has("loudnessMb") -> obj.optDouble("loudnessMb", 0.0) / 100.0
                obj.has("gainDb") -> obj.optDouble("gainDb", 0.0)
                else -> 0.0
            }
            val gainDb = rawLoudness.takeIf { it.isFinite() }?.coerceIn(-12.0, 12.0) ?: 0.0

            val compressorEnabled = obj.optBoolean("compressor", false)
            val compThresholdDb = obj.optDouble("compressorThresholdDb", -22.0).takeIf { it.isFinite() }?.coerceIn(-40.0, -4.0) ?: -22.0
            val compRatio = obj.optDouble("compressorRatio", 3.2).takeIf { it.isFinite() }?.coerceIn(1.2, 8.0) ?: 3.2

            val autoLevelerEnabled = obj.optBoolean("autoLeveler", false)
            val targetRmsDb = obj.optDouble("targetRmsDb", DEFAULT_TARGET_RMS_DB)
                .takeIf { it.isFinite() }?.coerceIn(-36.0, -6.0) ?: DEFAULT_TARGET_RMS_DB
            val maxBoostDb = obj.optDouble("maxBoostDb", DEFAULT_MAX_BOOST_DB)
                .takeIf { it.isFinite() }?.coerceIn(0.0, 18.0) ?: DEFAULT_MAX_BOOST_DB
            val maxCutDb = obj.optDouble("maxCutDb", DEFAULT_MAX_CUT_DB)
                .takeIf { it.isFinite() }?.coerceIn(0.0, 24.0) ?: DEFAULT_MAX_CUT_DB
            val gateThresholdDb = obj.optDouble("gateThresholdDb", DEFAULT_GATE_THRESHOLD_DB)
                .takeIf { it.isFinite() }?.coerceIn(-70.0, -24.0) ?: DEFAULT_GATE_THRESHOLD_DB

            activeConfig = DspConfig(
                enabled = parsedBands.isNotEmpty() || abs(gainDb) >= 0.05 || compressorEnabled || autoLevelerEnabled,
                bands = parsedBands,
                gainDb = gainDb,
                compressorEnabled = compressorEnabled,
                compThresholdDb = compThresholdDb,
                compRatio = compRatio,
                autoLevelerEnabled = autoLevelerEnabled,
                targetRmsDb = targetRmsDb,
                maxBoostDb = maxBoostDb,
                maxCutDb = maxCutDb,
                gateThresholdDb = gateThresholdDb
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.sampleRate == FormatUnsupported ||
            inputAudioFormat.channelCount <= 0
        ) {
            return AudioFormat.NOT_SET
        }
        return when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT -> inputAudioFormat
            else -> AudioFormat.NOT_SET
        }
    }

    override fun isActive(): Boolean {
        // Stay active whenever format is valid so toggling DSP live never stalls or rebuilds AudioTrack
        return inputAudioFormat != AudioFormat.NOT_SET
    }

    override fun onFlush() {
        compiledChain = null
    }

    override fun onReset() {
        compiledChain = null
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val fmt = inputAudioFormat
        val cfg = activeConfig

        // Ultra-fast passthrough when DSP is off: zero math, zero latency
        if (!cfg.enabled) {
            compiledChain = null
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val chain = ensureCompiledChain(cfg, fmt.sampleRate, fmt.channelCount)
        val out = replaceOutputBuffer(remaining)

        when (fmt.encoding) {
            C.ENCODING_PCM_16BIT -> processPcm16(inputBuffer, out, chain)
            C.ENCODING_PCM_FLOAT -> processPcmFloat(inputBuffer, out, chain)
            else -> out.put(inputBuffer)
        }
        out.flip()
    }

    private fun ensureCompiledChain(
        cfg: DspConfig,
        sampleRate: Int,
        channelCount: Int
    ): CompiledChain {
        val existing = compiledChain
        if (existing != null &&
            existing.config === cfg &&
            existing.sampleRate == sampleRate &&
            existing.channelCount == channelCount
        ) {
            return existing
        }

        val created = compileChain(cfg, sampleRate, channelCount)
        compiledChain = created
        return created
    }

    private fun processPcm16(input: ByteBuffer, output: ByteBuffer, chain: CompiledChain) {
        val chCount = chain.channelCount
        val frameBytes = chCount * 2
        val totalFrames = input.remaining() / frameBytes
        val frameSamples = chain.frameSamples
        val outSamples = chain.outSamples

        for (f in 0 until totalFrames) {
            for (ch in 0 until chCount) {
                frameSamples[ch] = input.short.toDouble() / 32768.0
            }
            processFrame(chain, frameSamples, outSamples)
            for (ch in 0 until chCount) {
                val pcm = (outSamples[ch] * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
                output.putShort(pcm)
            }
        }
        // Copy any trailing odd byte if present
        while (input.hasRemaining()) {
            output.put(input.get())
        }
    }

    private fun processPcmFloat(input: ByteBuffer, output: ByteBuffer, chain: CompiledChain) {
        val chCount = chain.channelCount
        val frameBytes = chCount * 4
        val totalFrames = input.remaining() / frameBytes
        val frameSamples = chain.frameSamples
        val outSamples = chain.outSamples

        for (f in 0 until totalFrames) {
            for (ch in 0 until chCount) {
                frameSamples[ch] = input.float.toDouble()
            }
            processFrame(chain, frameSamples, outSamples)
            for (ch in 0 until chCount) {
                output.putFloat(outSamples[ch].toFloat())
            }
        }
        while (input.hasRemaining()) {
            output.put(input.get())
        }
    }

    companion object {
        private const val FormatUnsupported = C.LENGTH_UNSET
        private val LN_10 = ln(10.0)
        private val DB_PER_LN = 20.0 / LN_10
        private val LN_PER_DB = LN_10 / 20.0
        private const val LIMITER_CEILING = 0.85
        private const val MIN_MEAN_SQUARE = 1e-12

        const val DEFAULT_TARGET_RMS_DB = -18.0
        const val DEFAULT_MAX_BOOST_DB = 12.0
        const val DEFAULT_MAX_CUT_DB = 15.0
        const val DEFAULT_GATE_THRESHOLD_DB = -46.0

        internal fun configForPreset(presetName: String?): DspConfig {
            val clean = presetName?.trim()?.lowercase(Locale.US)?.ifBlank { "off" } ?: "off"
            return when (clean) {
                "voice", "dialogue" -> DspConfig(
                    enabled = true,
                    bands = listOf(
                        BandSpec(150.0, -4.5, 0.707, FilterType.LOW_SHELF),
                        BandSpec(2200.0, 5.0, 0.9, FilterType.PEAKING),
                        BandSpec(4500.0, 2.0, 1.2, FilterType.PEAKING)
                    ),
                    gainDb = 2.5,
                    compressorEnabled = true,
                    compThresholdDb = -20.0,
                    compRatio = 2.6
                )
                "cinema", "movie" -> DspConfig(
                    enabled = true,
                    bands = listOf(
                        BandSpec(95.0, 4.0, 0.707, FilterType.LOW_SHELF),
                        BandSpec(340.0, -1.5, 1.1, FilterType.PEAKING),
                        BandSpec(2800.0, 1.8, 1.0, FilterType.PEAKING),
                        BandSpec(8000.0, 3.0, 0.707, FilterType.HIGH_SHELF)
                    ),
                    gainDb = 1.5,
                    compressorEnabled = false
                )
                "night" -> DspConfig(
                    enabled = true,
                    bands = listOf(
                        BandSpec(125.0, -5.0, 0.707, FilterType.LOW_SHELF),
                        BandSpec(1900.0, 4.0, 0.85, FilterType.PEAKING),
                        BandSpec(7500.0, -2.5, 0.707, FilterType.HIGH_SHELF)
                    ),
                    gainDb = 5.0,
                    compressorEnabled = true,
                    compThresholdDb = -25.0,
                    compRatio = 3.8
                )
                "bass" -> DspConfig(
                    enabled = true,
                    bands = listOf(
                        BandSpec(90.0, 6.0, 0.707, FilterType.LOW_SHELF),
                        BandSpec(165.0, 2.0, 1.1, FilterType.PEAKING),
                        BandSpec(330.0, -1.8, 1.2, FilterType.PEAKING)
                    ),
                    gainDb = 1.0,
                    compressorEnabled = false
                )
                "stable", "stable_volume", "leveler", "agc" -> DspConfig(
                    enabled = true,
                    bands = listOf(
                        BandSpec(80.0, 0.0, 0.707, FilterType.HIGH_PASS),
                        BandSpec(2400.0, 1.0, 0.9, FilterType.PEAKING)
                    ),
                    gainDb = 0.0,
                    compressorEnabled = false,
                    autoLevelerEnabled = true,
                    targetRmsDb = DEFAULT_TARGET_RMS_DB,
                    maxBoostDb = DEFAULT_MAX_BOOST_DB,
                    maxCutDb = DEFAULT_MAX_CUT_DB,
                    gateThresholdDb = DEFAULT_GATE_THRESHOLD_DB
                )
                else -> DspConfig(enabled = false)
            }
        }

        internal fun compileChain(
            cfg: DspConfig,
            sampleRate: Int,
            channelCount: Int
        ): CompiledChain {
            val sr = sampleRate.coerceAtLeast(8000).toDouble()
            val nyquist = sr * 0.48
            val biquads = cfg.bands.mapNotNull { spec ->
                val clampedFreq = spec.freqHz.coerceIn(25.0, nyquist)
                computeBiquad(spec.type, clampedFreq, spec.gainDb, spec.q, sr)
            }.toTypedArray()

            val linearGain = 10.0.pow(cfg.gainDb / 20.0)
            val compThresholdLinear = 10.0.pow(cfg.compThresholdDb / 20.0)
            val compNegSlope = -(1.0 - 1.0 / cfg.compRatio)
            // Smooth 8ms attack, 140ms release for natural dialogue compression
            val attackCoeff = exp(-1.0 / (0.008 * sr))
            val releaseCoeff = exp(-1.0 / (0.140 * sr))

            // True RMS AGC ballistics: responsive energy attack, smooth decay;
            // slow upward gain rise (no breathing) and faster smooth cut on loud scenes.
            val agcEnergyAttackCoeff = exp(-1.0 / (0.040 * sr))
            val agcEnergyReleaseCoeff = exp(-1.0 / (0.250 * sr))
            val agcRiseCoeff = exp(-1.0 / (0.650 * sr))
            val agcFallCoeff = exp(-1.0 / (0.110 * sr))
            val agcGateRelaxCoeff = exp(-1.0 / (1.200 * sr))

            // ~16 ms look-ahead buffer for transient peak protection ahead of softLimit()
            val lookAheadFrames = if (cfg.autoLevelerEnabled) {
                (sr * 0.016).toInt().coerceIn(64, 1024)
            } else {
                0
            }
            val limiterAttackCoeff = exp(-1.0 / (0.004 * sr))
            val limiterReleaseCoeff = exp(-1.0 / (0.140 * sr))

            return CompiledChain(
                config = cfg,
                sampleRate = sampleRate,
                channelCount = channelCount,
                enabled = cfg.enabled,
                bands = biquads,
                linearGain = linearGain,
                compressorEnabled = cfg.compressorEnabled,
                compThresholdDb = cfg.compThresholdDb,
                compThresholdLinear = compThresholdLinear,
                compNegSlope = compNegSlope,
                compRatio = cfg.compRatio,
                attackCoeff = attackCoeff,
                releaseCoeff = releaseCoeff,
                autoLevelerEnabled = cfg.autoLevelerEnabled,
                targetRmsDb = cfg.targetRmsDb,
                maxBoostDb = cfg.maxBoostDb,
                maxCutDb = cfg.maxCutDb,
                gateThresholdDb = cfg.gateThresholdDb,
                agcEnergyAttackCoeff = agcEnergyAttackCoeff,
                agcEnergyReleaseCoeff = agcEnergyReleaseCoeff,
                agcRiseCoeff = agcRiseCoeff,
                agcFallCoeff = agcFallCoeff,
                agcGateRelaxCoeff = agcGateRelaxCoeff,
                lookAheadFrames = lookAheadFrames,
                limiterAttackCoeff = limiterAttackCoeff,
                limiterReleaseCoeff = limiterReleaseCoeff
            )
        }

        internal fun processFrame(
            chain: CompiledChain,
            inputFrame: DoubleArray,
            outputFrame: DoubleArray
        ) {
            val chCount = chain.channelCount
            val bands = chain.bands
            val bandCount = bands.size
            val z1 = chain.z1
            val z2 = chain.z2
            val work = chain.frameSamples
            val staticGain = chain.linearGain

            var peak = 0.0
            var energySum = 0.0
            for (ch in 0 until chCount) {
                val raw = inputFrame[ch]
                var x = if (raw.isFinite()) raw else 0.0
                for (b in 0 until bandCount) {
                    val c = bands[b]
                    val z1b = z1[b]
                    val z2b = z2[b]
                    val y = c.b0 * x + z1b[ch]
                    z1b[ch] = c.b1 * x - c.a1 * y + z2b[ch]
                    z2b[ch] = c.b2 * x - c.a2 * y
                    x = if (y.isFinite()) y else 0.0
                }
                work[ch] = x
                val a = abs(x)
                if (a > peak) peak = a
                energySum += x * x
            }

            val compGain = if (chain.compressorEnabled) computeCompressorGain(chain, peak) else 1.0
            val delayLines = chain.delayLines

            if (chain.autoLevelerEnabled && delayLines != null) {
                val frameEnergy = energySum / chCount
                val agcGainLinear = computeAutoLevelerGain(chain, frameEnergy)
                val preLimitGain = staticGain * compGain * agcGainLinear
                val projectedPeak = peak * preLimitGain
                val limiterGain = computeLookAheadLimiterGain(chain, projectedPeak)
                val totalGain = preLimitGain * limiterGain

                val idx = chain.delayIndex
                for (ch in 0 until chCount) {
                    val line = delayLines[ch]
                    val delayed = line[idx]
                    line[idx] = work[ch]
                    outputFrame[ch] = sanitizeOutput(softLimit(delayed * totalGain))
                }
                val nextIdx = idx + 1
                chain.delayIndex = if (nextIdx >= chain.lookAheadFrames) 0 else nextIdx
            } else {
                val totalGain = staticGain * compGain
                for (ch in 0 until chCount) {
                    outputFrame[ch] = sanitizeOutput(softLimit(work[ch] * totalGain))
                }
            }
        }

        private fun computeCompressorGain(chain: CompiledChain, peak: Double): Double {
            val coeff = if (peak > chain.envLevel) chain.attackCoeff else chain.releaseCoeff
            val env = coeff * chain.envLevel + (1.0 - coeff) * peak
            chain.envLevel = env
            if (env <= chain.compThresholdLinear) return 1.0
            return (env / chain.compThresholdLinear).pow(chain.compNegSlope)
        }

        private fun computeAutoLevelerGain(chain: CompiledChain, frameEnergy: Double): Double {
            val safeEnergy = if (frameEnergy.isFinite() && frameEnergy > 0.0) frameEnergy else 0.0
            val eCoeff = if (safeEnergy > chain.agcMeanSquare) {
                chain.agcEnergyAttackCoeff
            } else {
                chain.agcEnergyReleaseCoeff
            }
            val meanSq = (eCoeff * chain.agcMeanSquare + (1.0 - eCoeff) * safeEnergy)
                .coerceAtLeast(MIN_MEAN_SQUARE)
            chain.agcMeanSquare = meanSq

            val rmsDb = 0.5 * ln(meanSq) * DB_PER_LN
            val currentGainDb = chain.agcGainDb

            val nextGainDb = if (rmsDb < chain.gateThresholdDb) {
                // Below noise gate: pause upward boosting and slowly relax gain toward 0 dB
                chain.agcGateRelaxCoeff * currentGainDb
            } else {
                val targetGainDb = (chain.targetRmsDb - rmsDb).coerceIn(-chain.maxCutDb, chain.maxBoostDb)
                val gCoeff = if (targetGainDb > currentGainDb) chain.agcRiseCoeff else chain.agcFallCoeff
                gCoeff * currentGainDb + (1.0 - gCoeff) * targetGainDb
            }

            val clampedGainDb = if (nextGainDb.isFinite()) {
                nextGainDb.coerceIn(-chain.maxCutDb, chain.maxBoostDb)
            } else {
                0.0
            }
            chain.agcGainDb = clampedGainDb
            return exp(clampedGainDb * LN_PER_DB)
        }

        private fun computeLookAheadLimiterGain(chain: CompiledChain, projectedPeak: Double): Double {
            val targetLimiterGain = if (projectedPeak.isFinite() && projectedPeak > LIMITER_CEILING) {
                (LIMITER_CEILING / projectedPeak).coerceIn(0.05, 1.0)
            } else {
                1.0
            }
            var gain = chain.limiterGain
            when {
                targetLimiterGain <= gain -> {
                    gain = chain.limiterAttackCoeff * gain + (1.0 - chain.limiterAttackCoeff) * targetLimiterGain
                    chain.limiterHoldRemaining = chain.lookAheadFrames
                }
                chain.limiterHoldRemaining > 0 -> {
                    chain.limiterHoldRemaining -= 1
                }
                else -> {
                    gain = chain.limiterReleaseCoeff * gain + (1.0 - chain.limiterReleaseCoeff) * targetLimiterGain
                }
            }
            gain = if (gain.isFinite()) gain.coerceIn(0.05, 1.0) else 1.0
            chain.limiterGain = gain
            return gain
        }

        private fun softLimit(sample: Double): Double {
            if (!sample.isFinite()) return 0.0
            val absS = abs(sample)
            if (absS <= LIMITER_CEILING) return sample
            val sign = if (sample >= 0.0) 1.0 else -1.0
            // Smooth saturation knee from 0.85 -> 0.992 (no harsh clipping!)
            val excess = (absS - LIMITER_CEILING) / 0.142
            return sign * (LIMITER_CEILING + 0.142 * tanh(excess))
        }

        private fun sanitizeOutput(sample: Double): Double {
            return if (sample.isFinite()) sample.coerceIn(-1.0, 1.0) else 0.0
        }

        internal fun computeBiquad(
            type: FilterType,
            freqHz: Double,
            gainDb: Double,
            q: Double,
            sampleRate: Double
        ): BiquadCoeffs? {
            if (type != FilterType.HIGH_PASS && abs(gainDb) < 0.01) return null
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val safeQ = q.coerceAtLeast(0.25)
            val alpha = sinW0 / (2.0 * safeQ)

            val b0: Double
            val b1: Double
            val b2: Double
            val a0: Double
            val a1: Double
            val a2: Double

            when (type) {
                FilterType.HIGH_PASS -> {
                    val onePlusCos = 1.0 + cosW0
                    b0 = onePlusCos * 0.5
                    b1 = -onePlusCos
                    b2 = onePlusCos * 0.5
                    a0 = 1.0 + alpha
                    a1 = -2.0 * cosW0
                    a2 = 1.0 - alpha
                }
                FilterType.PEAKING -> {
                    val a = 10.0.pow(gainDb / 40.0)
                    b0 = 1.0 + alpha * a
                    b1 = -2.0 * cosW0
                    b2 = 1.0 - alpha * a
                    a0 = 1.0 + alpha / a
                    a1 = -2.0 * cosW0
                    a2 = 1.0 - alpha / a
                }
                FilterType.LOW_SHELF -> {
                    val a = 10.0.pow(gainDb / 40.0)
                    val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                    b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)
                    b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
                    b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)
                    a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
                    a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
                    a2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha
                }
                FilterType.HIGH_SHELF -> {
                    val a = 10.0.pow(gainDb / 40.0)
                    val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                    b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)
                    b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
                    b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)
                    a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
                    a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
                    a2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha
                }
            }

            if (abs(a0) < 1e-12) return null
            return BiquadCoeffs(
                b0 = b0 / a0,
                b1 = b1 / a0,
                b2 = b2 / a0,
                a1 = a1 / a0,
                a2 = a2 / a0
            )
        }
    }
}
