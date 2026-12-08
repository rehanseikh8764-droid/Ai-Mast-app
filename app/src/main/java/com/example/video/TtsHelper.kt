package com.example.video

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class TtsHelper(context: Context) : TextToSpeech.OnInitListener {
    private val tag = "TtsHelper"
    private var tts: TextToSpeech? = null
    private val initDeferred = CompletableDeferred<Boolean>()
    private val utteranceMap = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val utteranceCounter = AtomicInteger(0)
    private var selectedPrimaryVoice: Voice? = null
    private var selectedOfflineFallbackVoice: Voice? = null

    init {
        tts = TextToSpeech(context.applicationContext, this)
    }

    override fun onInit(status: Int) {
        val engine = tts
        if (status != TextToSpeech.SUCCESS || engine == null) {
            Log.e(tag, "TTS initialization failed with status=$status")
            initDeferred.complete(false)
            return
        }

        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}

            override fun onDone(utteranceId: String?) {
                if (utteranceId != null) {
                    utteranceMap.remove(utteranceId)?.complete(true)
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId != null) {
                    utteranceMap.remove(utteranceId)?.complete(false)
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                Log.w(tag, "TTS utterance error id=$utteranceId code=$errorCode")
                if (utteranceId != null) {
                    utteranceMap.remove(utteranceId)?.complete(false)
                }
            }
        })

        val hiLocale = Locale("hi", "IN")
        val langResult = engine.setLanguage(hiLocale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.language = Locale.getDefault()
        }

        selectBestHindiFemaleVoices(engine)

        // Balanced, natural speaking rate & warm female pitch
        engine.setSpeechRate(0.98f)
        engine.setPitch(1.06f)

        initDeferred.complete(true)
    }

    private fun selectBestHindiFemaleVoices(engine: TextToSpeech) {
        try {
            val voices = engine.voices ?: return
            val hindiVoices = voices.filter {
                it.locale.language.equals("hi", ignoreCase = true)
            }
            if (hindiVoices.isEmpty()) return

            fun scoreVoice(v: Voice): Int {
                var score = 0
                val nameLower = v.name.lowercase(Locale.ROOT)
                if (v.locale.country.equals("IN", ignoreCase = true)) score += 100
                // Google TTS Hindi Female identifiers: hia, hic, hie, wavenet-a/c/d, etc.
                val femaleTokens = listOf("female", "hia", "hic", "hie", "f00", "swara", "neerja", "aditi", "lekha", "kalpana")
                val maleTokens = listOf("male", "hib", "hid", "m00", "hemant", "madhur", "prabhat")
                if (femaleTokens.any { nameLower.contains(it) }) score += 70
                if (maleTokens.any { nameLower.contains(it) }) score -= 80
                if (v.quality >= Voice.QUALITY_HIGH) score += 35
                if (v.isNetworkConnectionRequired) score += 20 // Neural/network voices sound more natural
                if (!v.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) score += 50
                return score
            }

            val sorted = hindiVoices.sortedByDescending { scoreVoice(it) }
            selectedPrimaryVoice = sorted.firstOrNull()
            selectedOfflineFallbackVoice = sorted.firstOrNull { !it.isNetworkConnectionRequired }

            selectedPrimaryVoice?.let {
                engine.voice = it
                Log.d(tag, "Selected primary Hindi voice: ${it.name} (network=${it.isNetworkConnectionRequired})")
            }
        } catch (e: Exception) {
            Log.w(tag, "Could not enumerate TTS voices: ${e.message}")
        }
    }

    suspend fun synthesizeTextToFile(text: String, outputFile: File): Boolean = withContext(Dispatchers.IO) {
        val ready = withTimeoutOrNull(10_000L) { initDeferred.await() } ?: false
        val engine = tts
        if (!ready || engine == null) return@withContext false

        val cleanText = text.trim()
        if (cleanText.isEmpty()) return@withContext false

        // Try primary (often natural network/neural female) voice first
        val primaryOk = synthesizeOnce(engine, cleanText, outputFile)
        if (primaryOk && outputFile.exists() && outputFile.length() > 44) {
            return@withContext true
        }

        // Fallback to offline Hindi female voice if network voice timed out or failed
        val fallback = selectedOfflineFallbackVoice
        if (fallback != null && fallback.name != engine.voice?.name) {
            Log.w(tag, "Retrying TTS with offline fallback voice: ${fallback.name}")
            engine.voice = fallback
            return@withContext synthesizeOnce(engine, cleanText, outputFile)
        }

        false
    }

    private suspend fun synthesizeOnce(engine: TextToSpeech, text: String, outputFile: File): Boolean {
        val utteranceId = "gk_tts_${utteranceCounter.incrementAndGet()}"
        val deferred = CompletableDeferred<Boolean>()
        utteranceMap[utteranceId] = deferred

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }

        val status = engine.synthesizeToFile(text, params, outputFile, utteranceId)
        if (status != TextToSpeech.SUCCESS) {
            utteranceMap.remove(utteranceId)
            return false
        }

        val completed = withTimeoutOrNull(35_000L) { deferred.await() }
        utteranceMap.remove(utteranceId)
        return completed == true
    }

    fun shutdown() {
        utteranceMap.values.forEach { it.complete(false) }
        utteranceMap.clear()
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}
