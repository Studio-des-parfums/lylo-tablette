package com.lylo.tablet.robot

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

private const val TAG = "LocalSpeechGate"

/**
 * Écoute locale gratuite (Android SpeechRecognizer) avant d'ouvrir une session vocale payante :
 * renvoie la première phrase entendue, ou null (silence / timeout / erreur).
 * [isAvailable] = false si le robot n'a pas de service de reconnaissance vocale.
 */
class LocalSpeechGate(context: Context) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var callback: ((String?) -> Unit)? = null

    val isAvailable: Boolean get() = SpeechRecognizer.isRecognitionAvailable(appContext)

    fun listen(language: String, timeoutMs: Long, onResult: (String?) -> Unit) = main.post {
        cancel()
        callback = onResult
        val r = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
            ?: return@post finish(null)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                finish(text?.takeIf { it.isNotBlank() })
            }
            override fun onError(error: Int) {
                Log.d(TAG, "Reconnaissance locale : erreur $error")
                finish(null)
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        runCatching { r.startListening(intent) }.onFailure { finish(null); return@post }
        main.postDelayed(timeoutRunnable, timeoutMs)
    }

    private val timeoutRunnable = Runnable { finish(null) }

    fun cancel() = main.post { finish(null, notify = false) }

    private fun finish(text: String?, notify: Boolean = true) {
        main.removeCallbacks(timeoutRunnable)
        recognizer?.runCatching { cancel(); destroy() }
        recognizer = null
        val cb = callback
        callback = null
        if (notify) cb?.invoke(text)
    }
}
