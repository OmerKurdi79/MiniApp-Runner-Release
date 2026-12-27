package com.example.util

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale

/**
 * Thin, lazily-initialized wrapper around Android's built-in [TextToSpeech].
 * Zero engine allocation until [speak] is called; safe to release via [cleanup].
 */
class NativeTtsHelper(private val context: Context) {

    companion object {
        private const val TAG = "NativeTtsHelper"
        private const val MIN_RATE = 0.25f
        private const val MAX_RATE = 3.0f
        private const val UTTERANCE_ID = "miniapp_tts"

        internal fun clampSpeechRate(rate: Float): Float {
            if (!rate.isFinite() || rate <= 0f) return 1.0f
            return rate.coerceIn(MIN_RATE, MAX_RATE)
        }

        internal fun parseLocale(lang: String?): Locale? {
            val clean = lang?.trim()?.replace('_', '-').orEmpty()
            if (clean.isEmpty()) return null
            val locale = Locale.forLanguageTag(clean)
            return locale.takeIf { it.language.isNotBlank() }
        }
    }

    private data class PendingUtterance(
        val text: String,
        val lang: String?,
        val rate: Float
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var isInitializing = false
    private var isReady = false
    private var isDestroyed = false
    private var pendingUtterance: PendingUtterance? = null

    fun isTtsAvailable(): Boolean {
        synchronized(lock) {
            if (isReady) return true
        }
        return try {
            val pm = context.packageManager
            val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            @Suppress("DEPRECATION")
            pm.queryIntentServices(intent, PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    fun speak(text: String, lang: String? = null, rate: Float = 1.0f): Boolean {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return false
        val safeRate = clampSpeechRate(rate)
        val utterance = PendingUtterance(cleanText, lang, safeRate)

        val readyEngine: TextToSpeech?
        synchronized(lock) {
            if (isDestroyed) return false
            if (isReady && tts != null) {
                readyEngine = tts
            } else {
                pendingUtterance = utterance
                readyEngine = null
                if (!isInitializing) {
                    isInitializing = true
                    mainHandler.post { initEngine() }
                }
            }
        }

        if (readyEngine != null) {
            mainHandler.post { performSpeak(readyEngine, utterance) }
        }
        return true
    }

    fun stopSpeaking(): Boolean {
        synchronized(lock) {
            pendingUtterance = null
        }
        val engine = synchronized(lock) { tts } ?: return true
        return try {
            engine.stop() == TextToSpeech.SUCCESS
        } catch (e: Exception) {
            Log.w(TAG, "TTS stop failed", e)
            false
        }
    }

    fun cleanup() {
        val engineToClose: TextToSpeech?
        synchronized(lock) {
            isDestroyed = true
            isInitializing = false
            isReady = false
            pendingUtterance = null
            engineToClose = tts
            tts = null
        }
        if (engineToClose != null) {
            mainHandler.post {
                runCatching { engineToClose.stop() }
                runCatching { engineToClose.shutdown() }
            }
        }
    }

    private fun initEngine() {
        synchronized(lock) {
            if (isDestroyed) {
                isInitializing = false
                return
            }
        }
        try {
            val engine = TextToSpeech(context.applicationContext) { status ->
                val toSpeak: PendingUtterance?
                val activeEngine: TextToSpeech?
                synchronized(lock) {
                    isInitializing = false
                    if (isDestroyed || status != TextToSpeech.SUCCESS) {
                        isReady = false
                        toSpeak = null
                        activeEngine = tts
                        tts = null
                    } else {
                        isReady = true
                        toSpeak = pendingUtterance
                        pendingUtterance = null
                        activeEngine = tts
                    }
                }
                if (status != TextToSpeech.SUCCESS || isDestroyed) {
                    if (activeEngine != null) {
                        runCatching { activeEngine.shutdown() }
                    }
                    Log.w(TAG, "TextToSpeech init failed with status=$status")
                } else if (activeEngine != null && toSpeak != null) {
                    performSpeak(activeEngine, toSpeak)
                }
            }
            synchronized(lock) {
                if (isDestroyed) {
                    runCatching { engine.shutdown() }
                } else {
                    tts = engine
                }
            }
        } catch (e: Exception) {
            synchronized(lock) {
                isInitializing = false
                isReady = false
                pendingUtterance = null
            }
            Log.w(TAG, "Unable to initialize TextToSpeech", e)
        }
    }

    private fun performSpeak(engine: TextToSpeech, utterance: PendingUtterance) {
        try {
            parseLocale(utterance.lang)?.let { locale ->
                val langResult = engine.setLanguage(locale)
                if (langResult == TextToSpeech.LANG_MISSING_DATA ||
                    langResult == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    Log.w(TAG, "TTS language not supported: ${utterance.lang}")
                }
            }
            engine.setSpeechRate(utterance.rate)
            engine.speak(utterance.text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID)
        } catch (e: Exception) {
            Log.w(TAG, "TTS speak failed", e)
        }
    }
}
