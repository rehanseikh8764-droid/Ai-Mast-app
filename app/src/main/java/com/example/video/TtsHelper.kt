package com.example.video

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume

class TtsHelper(context: Context) : TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private var isInitialized = false
    private val initListeners = mutableListOf<(Boolean) -> Unit>()

    init {
        tts = TextToSpeech(context.applicationContext, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("hi", "IN"))
            isInitialized = (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED)
            if (!isInitialized) {
                // Fallback to default locale if Hindi is missing
                tts?.language = Locale.getDefault()
                isInitialized = true
            }
        }
        synchronized(initListeners) {
            initListeners.forEach { it(isInitialized) }
            initListeners.clear()
        }
    }

    private suspend fun ensureInitialized(): Boolean {
        if (isInitialized) return true
        return suspendCancellableCoroutine { continuation ->
            synchronized(initListeners) {
                if (isInitialized) {
                    continuation.resume(true)
                } else {
                    initListeners.add { success -> continuation.resume(success) }
                }
            }
        }
    }

    suspend fun synthesizeTextToFile(text: String, outputFile: File): Boolean {
        ensureInitialized()
        return suspendCancellableCoroutine { continuation ->
            val utteranceId = "tts_${System.currentTimeMillis()}"
            val params = android.os.Bundle()
            
            val status = tts?.synthesizeToFile(text, params, outputFile, utteranceId)
            if (status == TextToSpeech.SUCCESS) {
                // To be robust, we can wait a brief moment or monitor completion via UtteranceProgressListener if needed
                // For simplicity in Android TTS file synthesis, let's also attach an UtteranceProgressListener
                tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) {
                        if (id == utteranceId && continuation.isActive) {
                            continuation.resume(true)
                        }
                    }
                    override fun onError(id: String?) {
                        if (id == utteranceId && continuation.isActive) {
                            continuation.resume(false)
                        }
                    }
                })
            } else {
                if (continuation.isActive) continuation.resume(false)
            }
        }
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}
