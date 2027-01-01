package com.example

import com.example.player.InlineAudioDspProcessor
import com.example.player.InlineAudioDspProcessor.BandSpec
import com.example.player.InlineAudioDspProcessor.DspConfig
import com.example.player.InlineAudioDspProcessor.FilterType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class InlineAudioDspTest {

    private val sampleRate = 48_000
    private val channels = 2

    private fun dbToAmp(db: Double): Double = 10.0.pow(db / 20.0)

    private fun rmsDb(samples: DoubleArray): Double {
        var sumSq = 0.0
        for (s in samples) sumSq += s * s
        val rms = sqrt((sumSq / samples.size).coerceAtLeast(1e-18))
        return 20.0 * log10(rms)
    }

    private fun renderSine(
        chain: InlineAudioDspProcessor.CompiledChain,
        freqHz: Double,
        rmsLevelDb: Double,
        durationSec: Double
    ): DoubleArray {
        val frames = (sampleRate * durationSec).toInt()
        val peakAmp = dbToAmp(rmsLevelDb) * sqrt(2.0)
        val input = DoubleArray(channels)
        val output = DoubleArray(channels)
        val recorded = DoubleArray(frames)
        for (f in 0 until frames) {
            val s = peakAmp * sin(2.0 * PI * freqHz * f / sampleRate)
            for (ch in 0 until channels) input[ch] = s
            InlineAudioDspProcessor.processFrame(chain, input, output)
            recorded[f] = output[0]
        }
        return recorded
    }

    @Test
    fun stablePresetMatchesSubtleNaturalTuning() {
        val stable = InlineAudioDspProcessor.configForPreset("stable")
        assertTrue(stable.enabled)
        assertTrue(stable.autoLevelerEnabled)
        assertFalse(stable.compressorEnabled)
        assertTrue(stable.bands.any { it.type == FilterType.HIGH_PASS && it.freqHz in 75.0..85.0 })
        val presence = stable.bands.firstOrNull { it.type == FilterType.PEAKING }
        assertTrue(presence != null && presence.gainDb in 0.0..1.2)

        assertEquals(stable, InlineAudioDspProcessor.configForPreset("stable_volume"))
        assertEquals(stable, InlineAudioDspProcessor.configForPreset("leveler"))
        assertEquals(stable, InlineAudioDspProcessor.configForPreset("agc"))

        for (legacy in listOf("voice", "cinema", "night", "bass", "off")) {
            assertFalse(InlineAudioDspProcessor.configForPreset(legacy).autoLevelerEnabled)
        }
    }

    @Test
    fun quietDialogueIsBoostedTowardTargetRms() {
        val cfg = InlineAudioDspProcessor.configForPreset("stable")
        val chain = InlineAudioDspProcessor.compileChain(cfg, sampleRate, channels)
        val output = renderSine(chain, freqHz = 1000.0, rmsLevelDb = -30.0, durationSec = 2.5)
        val tail = output.copyOfRange(output.size - sampleRate / 2, output.size)
        val outRmsDb = rmsDb(tail)

        assertTrue("Expected quiet -30 dBFS signal to be lifted significantly, got $outRmsDb dB", outRmsDb > -23.0)
        assertTrue("Expected boosted signal to stay near target -18 dBFS, got $outRmsDb dB", outRmsDb < -15.5)
        assertTrue("Expected AGC gain to remain <= maxBoostDb", chain.agcGainDb <= cfg.maxBoostDb + 0.01)
    }

    @Test
    fun loudSignalIsSmoothlyReducedWithoutClipping() {
        val cfg = InlineAudioDspProcessor.configForPreset("stable")
        val chain = InlineAudioDspProcessor.compileChain(cfg, sampleRate, channels)
        val output = renderSine(chain, freqHz = 1000.0, rmsLevelDb = -5.0, durationSec = 1.5)
        val tail = output.copyOfRange(output.size - sampleRate / 2, output.size)
        val outRmsDb = rmsDb(tail)

        assertTrue("Expected loud -5 dBFS signal to be pulled down toward target, got $outRmsDb dB", outRmsDb < -13.0)
        assertTrue("Expected negative AGC gain, got ${chain.agcGainDb}", chain.agcGainDb < -5.0)
        for (s in output) {
            assertTrue("Non-finite sample detected", s.isFinite())
            assertTrue("Sample out of bounds: $s", abs(s) <= 1.0)
        }
    }

    @Test
    fun silenceBelowGateDoesNotBoostBackgroundNoise() {
        val cfg = InlineAudioDspProcessor.configForPreset("stable")
        val chain = InlineAudioDspProcessor.compileChain(cfg, sampleRate, channels)

        // Pure sub-gate noise floor (-56 dBFS RMS, well below -46 dBFS gate)
        val noise = renderSine(chain, freqHz = 500.0, rmsLevelDb = -56.0, durationSec = 2.0)
        assertTrue("AGC should not boost below gate, got ${chain.agcGainDb} dB", chain.agcGainDb <= 0.05)
        val tailRms = rmsDb(noise.copyOfRange(noise.size - sampleRate / 2, noise.size))
        assertTrue("Sub-gate output should not be amplified, got $tailRms dB", tailRms < -55.0)

        // Boost during speech, then verify silence relaxes gain back toward 0 dB
        renderSine(chain, freqHz = 1000.0, rmsLevelDb = -30.0, durationSec = 2.0)
        val peakBoostDb = chain.agcGainDb
        assertTrue("Expected boost during speech", peakBoostDb > 6.0)

        renderSine(chain, freqHz = 500.0, rmsLevelDb = -60.0, durationSec = 4.0)
        assertTrue(
            "Expected gain to relax toward 0 dB during silence (was $peakBoostDb, now ${chain.agcGainDb})",
            chain.agcGainDb < peakBoostDb * 0.3
        )
    }

    @Test
    fun lookAheadLimiterDucksTransientAndReleasesSmoothly() {
        val cfg = DspConfig(
            enabled = true,
            autoLevelerEnabled = true,
            targetRmsDb = -18.0,
            maxBoostDb = 0.0,
            maxCutDb = 12.0,
            gateThresholdDb = -46.0
        )
        val chain = InlineAudioDspProcessor.compileChain(cfg, sampleRate, channels)
        val input = DoubleArray(channels)
        val output = DoubleArray(channels)

        // Feed a short loud transient burst (1.5 amplitude) for 20 ms
        val burstFrames = (sampleRate * 0.020).toInt()
        for (f in 0 until burstFrames) {
            input[0] = 1.5
            input[1] = 1.5
            InlineAudioDspProcessor.processFrame(chain, input, output)
            assertTrue(output[0].isFinite() && abs(output[0]) <= 1.0)
        }
        val gainAfterBurst = chain.limiterGain
        assertTrue("Expected look-ahead limiter to duck loud transient, got $gainAfterBurst", gainAfterBurst < 0.7)

        // Immediately after transient ends, limiter must NOT snap straight back to 1.0
        input[0] = 0.0
        input[1] = 0.0
        repeat(100) {
            InlineAudioDspProcessor.processFrame(chain, input, output)
        }
        val gainShortlyAfter = chain.limiterGain
        assertTrue(
            "Expected smooth hold/release rather than instant snap-back (after=$gainAfterBurst, soon=$gainShortlyAfter)",
            gainShortlyAfter < 0.8
        )

        // After sustained quiet (> 1 s), limiter smoothly recovers close to 1.0
        repeat(sampleRate) {
            InlineAudioDspProcessor.processFrame(chain, input, output)
        }
        assertTrue("Expected limiter to recover smoothly near 1.0, got ${chain.limiterGain}", chain.limiterGain > 0.98)
    }

    @Test
    fun highPassAttenuatesSubRumbleAndPassesMidrange() {
        val cfg = DspConfig(
            enabled = true,
            bands = listOf(BandSpec(freqHz = 80.0, gainDb = 0.0, q = 0.707, type = FilterType.HIGH_PASS))
        )
        val subChain = InlineAudioDspProcessor.compileChain(cfg, sampleRate, channels)
        val subOut = renderSine(subChain, freqHz = 25.0, rmsLevelDb = -18.0, durationSec = 0.5)
        val subRms = rmsDb(subOut.copyOfRange(subOut.size / 2, subOut.size))

        val midChain = InlineAudioDspProcessor.compileChain(cfg, sampleRate, channels)
        val midOut = renderSine(midChain, freqHz = 1000.0, rmsLevelDb = -18.0, durationSec = 0.5)
        val midRms = rmsDb(midOut.copyOfRange(midOut.size / 2, midOut.size))

        assertTrue("Expected 25 Hz sub-rumble attenuated heavily, got $subRms dB", subRms < -34.0)
        assertTrue("Expected 1 kHz midrange passed near -18 dB, got $midRms dB", abs(midRms - (-18.0)) < 0.5)
    }

    @Test
    fun extremeAndNonFiniteInputsStayFiniteAndBounded() {
        val cfg = InlineAudioDspProcessor.configForPreset("stable")
        val chain = InlineAudioDspProcessor.compileChain(cfg, sampleRate, channels)
        val extremeInputs = doubleArrayOf(
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY,
            100.0,
            -100.0,
            0.0,
            1e9,
            -1e9
        )
        val input = DoubleArray(channels)
        val output = DoubleArray(channels)

        for (v in extremeInputs) {
            repeat(64) {
                input[0] = v
                input[1] = -v
                InlineAudioDspProcessor.processFrame(chain, input, output)
                for (ch in 0 until channels) {
                    val s = output[ch]
                    assertTrue("Expected finite sample for input $v, got $s", s.isFinite())
                    assertTrue("Expected bounded sample in [-1, 1] for input $v, got $s", s in -1.0..1.0)
                }
            }
        }
        assertTrue(chain.agcGainDb.isFinite())
        assertTrue(chain.limiterGain.isFinite())
    }
}
