package dev.clicky.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/**
 * Speaks Clicky's replies with the phone's built-in text-to-speech engine
 * (the on-device stand-in for the Mac app's ElevenLabs voice).
 */
class ClickyVoice(context: Context) {

    private val mainThreadHandler = Handler(Looper.getMainLooper())
    private var isEngineReady = false
    private var pendingReplyBeforeEngineReady: Pair<String, () -> Unit>? = null
    private var onCurrentReplyFinished: (() -> Unit)? = null
    private var currentReplyUtteranceId: String? = null
    private var utteranceCounter = 0

    private val textToSpeech: TextToSpeech = TextToSpeech(context.applicationContext) { initializationStatus ->
        isEngineReady = initializationStatus == TextToSpeech.SUCCESS
        if (!isEngineReady) Log.w(LOG_TAG, "Text-to-speech engine failed to start ($initializationStatus)")
        if (isEngineReady) textToSpeech.language = Locale.getDefault()
        pendingReplyBeforeEngineReady?.let { (pendingReplyText, pendingOnFinished) ->
            pendingReplyBeforeEngineReady = null
            speak(pendingReplyText, pendingOnFinished)
        }
    }

    init {
        textToSpeech.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) = finishReplyOnMainThread(utteranceId)
            @Deprecated("Required override on older APIs")
            override fun onError(utteranceId: String?) = finishReplyOnMainThread(utteranceId)
            override fun onError(utteranceId: String?, errorCode: Int) = finishReplyOnMainThread(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = finishReplyOnMainThread(utteranceId)
        })
    }

    val isSpeaking: Boolean
        get() = onCurrentReplyFinished != null

    /** Speaks [replyText], replacing anything already being said. [onFinished] runs on the main thread. */
    fun speak(replyText: String, onFinished: () -> Unit) {
        if (!isEngineReady) {
            pendingReplyBeforeEngineReady = replyText to onFinished
            return
        }
        utteranceCounter += 1
        val replyUtteranceId = "clicky-reply-$utteranceCounter"
        onCurrentReplyFinished = onFinished
        currentReplyUtteranceId = replyUtteranceId
        val speakResult = textToSpeech.speak(replyText, TextToSpeech.QUEUE_FLUSH, null, replyUtteranceId)
        if (speakResult != TextToSpeech.SUCCESS) finishReplyOnMainThread(replyUtteranceId)
    }

    fun stopSpeaking() {
        pendingReplyBeforeEngineReady = null
        // Clear first so the engine's own onStop event for this reply is ignored.
        val stoppedReplyCallback = onCurrentReplyFinished
        onCurrentReplyFinished = null
        currentReplyUtteranceId = null
        textToSpeech.stop()
        stoppedReplyCallback?.invoke()
    }

    fun shutdown() {
        onCurrentReplyFinished = null
        textToSpeech.stop()
        textToSpeech.shutdown()
    }

    /**
     * Ignores events for older replies: QUEUE_FLUSH fires onStop for the reply
     * being cut off, and that must not end the reply that replaced it.
     */
    private fun finishReplyOnMainThread(finishedUtteranceId: String?) {
        mainThreadHandler.post {
            if (finishedUtteranceId == null || finishedUtteranceId != currentReplyUtteranceId) return@post
            val finishedCallback = onCurrentReplyFinished ?: return@post
            onCurrentReplyFinished = null
            currentReplyUtteranceId = null
            finishedCallback()
        }
    }

    private companion object {
        const val LOG_TAG = "ClickyVoice"
    }
}
