package dev.clicky.android

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Hold-to-talk on top of Android's built-in speech recognizer, the phone's
 * equivalent of the Mac app's ctrl+option push-to-talk with Apple Speech.
 *
 * Android's recognizer stops on its own after a pause, but push-to-talk
 * should keep listening for as long as the bubble is held. So each finished
 * segment is saved and listening restarts until the user lets go.
 * Must be used from the main thread.
 */
class PushToTalkListener(
    private val context: Context,
    /** 0..1 microphone loudness for the bubble's waveform. */
    private val onMicrophoneLevelChanged: (Float) -> Unit,
) {
    private var speechRecognizer: SpeechRecognizer? = null
    private val finishedTranscriptSegments = mutableListOf<String>()
    private var newestPartialTranscript = ""
    private var isHoldingToTalk = false
    private var waitingForFinalResult: CompletableDeferred<Unit>? = null

    val isSpeechRecognitionAvailable: Boolean
        get() = SpeechRecognizer.isRecognitionAvailable(context)

    fun startListening() {
        finishedTranscriptSegments.clear()
        newestPartialTranscript = ""
        isHoldingToTalk = true
        startRecognizerSegment()
    }

    /** Call when the user lets go of the bubble. Returns everything they said (may be empty). */
    suspend fun finishListeningAndGetTranscript(): String {
        isHoldingToTalk = false
        val finalResultSignal = CompletableDeferred<Unit>()
        waitingForFinalResult = finalResultSignal
        speechRecognizer?.stopListening()
        // Recognizers normally answer within a second of stopListening; don't hang forever if one doesn't.
        withTimeoutOrNull(4_000) { finalResultSignal.await() }
        waitingForFinalResult = null
        onMicrophoneLevelChanged(0f)
        return fullTranscript()
    }

    fun cancel() {
        isHoldingToTalk = false
        speechRecognizer?.cancel()
        waitingForFinalResult?.complete(Unit)
        onMicrophoneLevelChanged(0f)
    }

    fun destroy() {
        cancel()
        speechRecognizer?.destroy()
        speechRecognizer = null
    }

    private fun fullTranscript(): String =
        (finishedTranscriptSegments + newestPartialTranscript)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .trim()

    private fun startRecognizerSegment() {
        val activeSpeechRecognizer = speechRecognizer
            ?: SpeechRecognizer.createSpeechRecognizer(context).also { createdSpeechRecognizer ->
                createdSpeechRecognizer.setRecognitionListener(recognitionListener)
                speechRecognizer = createdSpeechRecognizer
            }
        val recognizerIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        activeSpeechRecognizer.startListening(recognizerIntent)
    }

    private fun finishSegment(segmentTranscript: String?) {
        val bestSegmentTranscript = segmentTranscript?.takeIf { it.isNotBlank() } ?: newestPartialTranscript
        if (bestSegmentTranscript.isNotBlank()) finishedTranscriptSegments += bestSegmentTranscript
        newestPartialTranscript = ""

        if (isHoldingToTalk) {
            // The recognizer gave up after a pause but the user is still holding: keep listening.
            startRecognizerSegment()
        } else {
            waitingForFinalResult?.complete(Unit)
        }
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            val bestTranscript = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
            finishSegment(bestTranscript)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { newestPartialTranscript = it }
        }

        override fun onError(errorCode: Int) {
            Log.d(LOG_TAG, "Recognizer error $errorCode")
            // "No match" and "speech timeout" just mean silence: treat as an empty segment.
            finishSegment(null)
        }

        override fun onRmsChanged(rmsDecibels: Float) {
            // Recognizers report roughly -2..10 dB; map that onto 0..1.
            onMicrophoneLevelChanged(((rmsDecibels + 2f) / 12f).coerceIn(0f, 1f))
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private companion object {
        const val LOG_TAG = "ClickyVoiceInput"
    }
}
