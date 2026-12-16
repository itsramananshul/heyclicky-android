package dev.clicky.android

import android.Manifest
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.PointF
import android.hardware.input.InputManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Clicky's brain while it is switched on. It is the Android counterpart of
 * the Mac app's CompanionManager: it owns the bubble, the cursor overlay,
 * screen sharing, voice in and out, and the conversation, and runs the
 * hold-to-talk -> screenshot -> AI -> point + speak loop.
 *
 * When pointing starts a task that takes several taps, Clicky doesn't stop
 * after the first one: each time the user touches the screen it looks again
 * and points at the next step, until the AI says the task is [DONE], the
 * user taps the bubble to stop, or nobody touches the phone for a while.
 *
 * It runs as a foreground service because Android only allows screen sharing
 * and background microphone use from one, with a visible notification.
 */
class ClickyOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var clickySettings: ClickySettings
    private lateinit var clickyVoice: ClickyVoice
    private lateinit var pushToTalkListener: PushToTalkListener
    private lateinit var typeQuestionPanel: TypeQuestionPanel
    private val visionChatClient = VisionChatClient()

    private var screenCaptureSession: ScreenCaptureSession? = null
    private var cursorOverlayView: CursorOverlayView? = null
    private var cursorOverlayLayoutParams: WindowManager.LayoutParams? = null
    private var buddyBubbleView: BuddyBubbleView? = null
    private var buddyBubbleLayoutParams: WindowManager.LayoutParams? = null
    private var bubbleSnapAnimator: ValueAnimator? = null

    private var currentAnswerJob: Job? = null
    private var pendingCaptionHideJob: Job? = null
    private var pendingCursorReturnJob: Job? = null
    private val conversationHistory = ArrayDeque<ConversationExchange>()
    private var activeGuidedTask: GuidedTask? = null
    private var guidedTaskIdleTimeoutJob: Job? = null
    private var isShuttingDown = false

    private var buddyVoiceState: BuddyVoiceState = BuddyVoiceState.Idle
        set(value) {
            field = value
            buddyBubbleView?.buddyVoiceState = value
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        clickySettings = ClickySettings(this)
        clickyVoice = ClickyVoice(this)
        pushToTalkListener = PushToTalkListener(this) { microphoneLevel ->
            buddyBubbleView?.updateMicrophoneLevel(microphoneLevel)
        }
        typeQuestionPanel = TypeQuestionPanel(this, windowManager)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> startClicky(intent)
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startClicky(startIntent: Intent) {
        val projectionResultCode = startIntent.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, 0)
        val projectionResultData = IntentCompat.getParcelableExtra(startIntent, EXTRA_PROJECTION_RESULT_DATA, Intent::class.java)
        if (projectionResultData == null) {
            stopSelf()
            return
        }

        // Android requires the service to be in the foreground before it may use the screen-sharing token.
        startForegroundWithNotification()

        // A second start (user tapped start again) replaces the previous screen-sharing session.
        screenCaptureSession?.stop()
        val mediaProjection = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(projectionResultCode, projectionResultData)
        if (mediaProjection == null) {
            // The consent was already used or was refused: Clicky can't see, so don't pretend to be on.
            Log.w(LOG_TAG, "Screen-sharing consent was not usable")
            stopSelf()
            return
        }
        screenCaptureSession = ScreenCaptureSession(this, mediaProjection) {
            // The user stopped sharing from the status bar, or the system ended it: Clicky can't see, so turn off.
            serviceScope.launch { if (!isShuttingDown) stopSelf() }
        }.also { it.start() }

        if (buddyBubbleView == null) addOverlayWindows()
        mutableIsRunning.value = true

        // The Mac buddy greets with "hey! i'm clicky" the first time it shows up.
        showCaptionForAWhile("hey! i'm clicky. hold me to talk, or tap me to type.", visibleMillis = 4_000)
    }

    // region Overlay windows

    private fun addOverlayWindows() {
        val screenBounds = windowManager.maximumWindowMetrics.bounds

        val newCursorOverlayView = CursorOverlayView(this)
        val newCursorOverlayLayoutParams = WindowManager.LayoutParams(
            screenBounds.width(),
            screenBounds.height(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            // Android 12+ blocks touches under a full-screen overlay from another app
            // unless it is at most this see-through. Staying at the limit keeps every
            // app underneath fully usable while Clicky draws on top.
            alpha = maximumOverlayOpacityThatStillPassesTouches()
            title = "Clicky cursor"
        }
        windowManager.addView(newCursorOverlayView, newCursorOverlayLayoutParams)
        cursorOverlayView = newCursorOverlayView
        cursorOverlayLayoutParams = newCursorOverlayLayoutParams

        val bubbleWindowSize = dp(76f).toInt()
        val newBuddyBubbleView = BuddyBubbleView(
            context = this,
            onHoldToTalkStarted = ::handleHoldToTalkStarted,
            onHoldToTalkReleased = ::handleHoldToTalkReleased,
            onQuickTap = ::handleBubbleQuickTap,
            onDragBy = ::moveBubbleBy,
            onDragFinished = ::snapBubbleToNearestEdge,
            onTouchOutsideBubble = ::handleTouchOutsideBubble,
        )
        val newBuddyBubbleLayoutParams = WindowManager.LayoutParams(
            bubbleWindowSize,
            bubbleWindowSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                // Lets Clicky notice the user tapping the thing it pointed at, so the cursor can fly home.
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            x = bubbleXForEdge(isOnLeftEdge = clickySettings.savedBubbleIsOnLeftEdge, bubbleWindowSize = bubbleWindowSize)
            y = (screenBounds.height() * clickySettings.savedBubbleVerticalPositionFraction).toInt()
                .coerceIn(0, screenBounds.height() - bubbleWindowSize)
            title = "Clicky bubble"
        }
        windowManager.addView(newBuddyBubbleView, newBuddyBubbleLayoutParams)
        buddyBubbleView = newBuddyBubbleView
        buddyBubbleLayoutParams = newBuddyBubbleLayoutParams
    }

    private fun maximumOverlayOpacityThatStillPassesTouches(): Float =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
        } else {
            1f
        }

    private fun removeOverlayWindows() {
        typeQuestionPanel.dismiss()
        bubbleSnapAnimator?.cancel()
        buddyBubbleView?.let { windowManager.removeView(it) }
        cursorOverlayView?.let { windowManager.removeView(it) }
        buddyBubbleView = null
        cursorOverlayView = null
    }

    private fun bubbleCenterOnScreen(): PointF {
        val bubbleView = buddyBubbleView ?: return PointF(0f, 0f)
        val bubbleLocationOnScreen = IntArray(2)
        bubbleView.getLocationOnScreen(bubbleLocationOnScreen)
        return PointF(
            bubbleLocationOnScreen[0] + bubbleView.width / 2f,
            bubbleLocationOnScreen[1] + bubbleView.height / 2f,
        )
    }

    /** The bubble hugs an edge, poking a little past it so it doesn't cover much of the app underneath. */
    private fun bubbleXForEdge(isOnLeftEdge: Boolean, bubbleWindowSize: Int): Int {
        val screenWidth = windowManager.maximumWindowMetrics.bounds.width()
        val edgeInset = dp(2f).toInt()
        return if (isOnLeftEdge) edgeInset else screenWidth - bubbleWindowSize - edgeInset
    }

    private fun moveBubbleBy(horizontalDeltaPixels: Float, verticalDeltaPixels: Float) {
        val bubbleView = buddyBubbleView ?: return
        val bubbleLayoutParams = buddyBubbleLayoutParams ?: return
        val screenBounds = windowManager.maximumWindowMetrics.bounds
        bubbleSnapAnimator?.cancel()
        bubbleLayoutParams.x = (bubbleLayoutParams.x + horizontalDeltaPixels.toInt())
            .coerceIn(0, screenBounds.width() - bubbleLayoutParams.width)
        bubbleLayoutParams.y = (bubbleLayoutParams.y + verticalDeltaPixels.toInt())
            .coerceIn(0, screenBounds.height() - bubbleLayoutParams.height)
        windowManager.updateViewLayout(bubbleView, bubbleLayoutParams)
    }

    private fun snapBubbleToNearestEdge() {
        val bubbleView = buddyBubbleView ?: return
        val bubbleLayoutParams = buddyBubbleLayoutParams ?: return
        val screenBounds = windowManager.maximumWindowMetrics.bounds
        val bubbleIsOnLeftHalf = bubbleLayoutParams.x + bubbleLayoutParams.width / 2 < screenBounds.width() / 2
        val snappedX = bubbleXForEdge(isOnLeftEdge = bubbleIsOnLeftHalf, bubbleWindowSize = bubbleLayoutParams.width)

        bubbleSnapAnimator?.cancel()
        bubbleSnapAnimator = ValueAnimator.ofInt(bubbleLayoutParams.x, snappedX).apply {
            duration = 220
            addUpdateListener { animator ->
                bubbleLayoutParams.x = animator.animatedValue as Int
                if (bubbleView.isAttachedToWindow) windowManager.updateViewLayout(bubbleView, bubbleLayoutParams)
            }
            start()
        }
        clickySettings.savedBubbleIsOnLeftEdge = bubbleIsOnLeftHalf
        clickySettings.savedBubbleVerticalPositionFraction = bubbleLayoutParams.y.toFloat() / screenBounds.height()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // After a rotation, stretch the cursor layer to the new screen and put the bubble back on its edge.
        val screenBounds = windowManager.maximumWindowMetrics.bounds
        cursorOverlayView?.let { overlayView ->
            cursorOverlayLayoutParams?.let { overlayLayoutParams ->
                overlayLayoutParams.width = screenBounds.width()
                overlayLayoutParams.height = screenBounds.height()
                windowManager.updateViewLayout(overlayView, overlayLayoutParams)
            }
        }
        buddyBubbleView?.let { bubbleView ->
            buddyBubbleLayoutParams?.let { bubbleLayoutParams ->
                bubbleLayoutParams.x = bubbleXForEdge(clickySettings.savedBubbleIsOnLeftEdge, bubbleLayoutParams.width)
                bubbleLayoutParams.y = (screenBounds.height() * clickySettings.savedBubbleVerticalPositionFraction).toInt()
                    .coerceIn(0, screenBounds.height() - bubbleLayoutParams.height)
                windowManager.updateViewLayout(bubbleView, bubbleLayoutParams)
            }
        }
    }

    // endregion

    // region Bubble gestures

    private fun handleHoldToTalkStarted() {
        // Talking in the middle of a guided task is feedback on it, so the task stays.
        interruptCurrentAnswer(endGuidedTask = false)
        typeQuestionPanel.dismiss()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            endGuidedTask()
            showCaptionForAWhile("i need microphone access to hear you. open the clicky app to turn it on, or tap me to type.")
            return
        }
        if (!pushToTalkListener.isSpeechRecognitionAvailable) {
            endGuidedTask()
            showCaptionForAWhile("this phone has no speech recognizer i can use. tap me to type instead.")
            return
        }
        buddyVoiceState = BuddyVoiceState.Listening
        pushToTalkListener.startListening()
    }

    private fun handleHoldToTalkReleased() {
        if (buddyVoiceState != BuddyVoiceState.Listening) return
        buddyVoiceState = BuddyVoiceState.Thinking
        currentAnswerJob?.cancel()
        currentAnswerJob = serviceScope.launch {
            val spokenQuestion = pushToTalkListener.finishListeningAndGetTranscript()
            if (spokenQuestion.isBlank()) {
                // The cursor already left its step, so there is nothing to carry on from.
                endGuidedTask()
                buddyVoiceState = BuddyVoiceState.Idle
                showCaptionForAWhile("i didn't catch that. hold me while you talk, or tap me to type.")
                return@launch
            }
            answerQuestionAboutScreen(messageForAi(spokenQuestion), userText = spokenQuestion)
        }
    }

    private fun handleBubbleQuickTap() {
        val clickyIsBusy = buddyVoiceState != BuddyVoiceState.Idle
        val cursorIsOut = cursorOverlayView?.isPointing == true
        when {
            // Tapping a talking, thinking or guiding Clicky means "stop".
            clickyIsBusy || cursorIsOut || activeGuidedTask != null -> interruptCurrentAnswer()
            typeQuestionPanel.isShowing -> typeQuestionPanel.dismiss()
            else -> {
                cursorOverlayView?.hideCaption()
                typeQuestionPanel.show { typedQuestion ->
                    // Only one answer at a time: a newer question replaces an unfinished one.
                    currentAnswerJob?.cancel()
                    currentAnswerJob = serviceScope.launch {
                        answerQuestionAboutScreen(messageForAi(typedQuestion), userText = typedQuestion)
                    }
                }
            }
        }
    }

    /**
     * The user touched somewhere else on the phone, most likely the thing
     * Clicky pointed at. In a guided task that means "next step"; otherwise
     * the cursor's job is done and it flies home.
     */
    private fun handleTouchOutsideBubble() {
        if (cursorOverlayView?.isPointing != true) return
        if (buddyVoiceState == BuddyVoiceState.Thinking) return
        pendingCursorReturnJob?.cancel()
        activeGuidedTask?.let { guidedTask ->
            lookAgainForTheNextStep(guidedTask)
            return
        }
        returnCursorToBubble()
        if (buddyVoiceState == BuddyVoiceState.Idle) cursorOverlayView?.hideCaption()
    }

    /** A new question starts a guided task; one asked in the middle of a task is feedback on it. */
    private fun messageForAi(userText: String): String {
        val ongoingGuidedTask = activeGuidedTask ?: run {
            activeGuidedTask = GuidedTask(goal = userText)
            return userText
        }
        ongoingGuidedTask.feedbackDuringTask += userText
        return CompanionPrompt.guidedTaskFeedbackMessage(
            goal = ongoingGuidedTask.goal,
            finishedStepCount = ongoingGuidedTask.finishedStepCount,
            userFeedback = userText,
        )
    }

    private fun lookAgainForTheNextStep(guidedTask: GuidedTask) {
        // Stop talking about the step they already did. stopSpeaking() runs its
        // finish callback right away, so the idle timeout it arms is cancelled after it.
        clickyVoice.stopSpeaking()
        guidedTaskIdleTimeoutJob?.cancel()
        pendingCaptionHideJob?.cancel()
        cursorOverlayView?.hideCaption()
        returnCursorToBubble()
        guidedTask.finishedStepCount += 1
        buddyVoiceState = BuddyVoiceState.Thinking

        currentAnswerJob?.cancel()
        currentAnswerJob = serviceScope.launch {
            // The touch is reported as the finger goes down: give the app time to react to it.
            delay(GUIDED_STEP_REACTION_MILLIS)
            answerQuestionAboutScreen(
                messageForAi = CompanionPrompt.guidedTaskNextStepMessage(
                    goal = guidedTask.goal,
                    finishedStepCount = guidedTask.finishedStepCount,
                    feedbackDuringTask = guidedTask.feedbackDuringTask,
                ),
                userText = "(did that step)",
                maximumScreenSettleWaitMillis = GUIDED_STEP_SCREEN_SETTLE_MAXIMUM_MILLIS,
            )
        }
    }

    private fun endGuidedTask() {
        activeGuidedTask = null
        guidedTaskIdleTimeoutJob?.cancel()
        guidedTaskIdleTimeoutJob = null
    }

    /** A guided task nobody touches for a while is over: the cursor shouldn't hover forever. */
    private fun armGuidedTaskIdleTimeout() {
        guidedTaskIdleTimeoutJob?.cancel()
        guidedTaskIdleTimeoutJob = serviceScope.launch {
            delay(GUIDED_TASK_IDLE_TIMEOUT_MILLIS)
            endGuidedTask()
            cursorOverlayView?.hideCaption()
            returnCursorToBubble()
        }
    }

    // endregion

    // region Answer pipeline

    /**
     * Hide Clicky -> grab one screen frame -> ask the AI -> fly the cursor to
     * whatever it pointed at -> speak the reply while showing it as a caption.
     *
     * [messageForAi] is what the model reads; [userText] is what the
     * conversation history remembers the user saying.
     */
    private suspend fun answerQuestionAboutScreen(
        messageForAi: String,
        userText: String,
        maximumScreenSettleWaitMillis: Long = FIRST_ANSWER_SCREEN_SETTLE_MAXIMUM_MILLIS,
    ) {
        buddyVoiceState = BuddyVoiceState.Thinking
        pendingCaptionHideJob?.cancel()
        cursorOverlayView?.hideCaption()
        returnCursorToBubble()

        val aiEndpointSettings = clickySettings.loadAiEndpointSettings()
        if (!aiEndpointSettings.isComplete) {
            endGuidedTask()
            buddyVoiceState = BuddyVoiceState.Idle
            showCaptionForAWhile("i don't have an ai to think with yet. open the clicky app and add one under \"your ai\".")
            return
        }

        val activeScreenCaptureSession = screenCaptureSession ?: return
        try {
            val capturedScreenFrame = captureScreenWithoutClicky(activeScreenCaptureSession, maximumScreenSettleWaitMillis)
            Log.i(
                LOG_TAG,
                "Asking ${aiEndpointSettings.modelName} with a " +
                    "${capturedScreenFrame.screenshotWidthInPixels}x${capturedScreenFrame.screenshotHeightInPixels} screenshot",
            )

            val fullModelReplyText = visionChatClient.askAboutScreenshot(
                aiEndpointSettings = aiEndpointSettings,
                systemPrompt = CompanionPrompt.companionVoiceResponseSystemPrompt,
                conversationHistory = conversationHistory.toList(),
                screenshotJpegBytes = capturedScreenFrame.jpegBytes,
                screenshotWidthInPixels = capturedScreenFrame.screenshotWidthInPixels,
                screenshotHeightInPixels = capturedScreenFrame.screenshotHeightInPixels,
                userQuestion = messageForAi,
            )
            val pointingParseResult = PointTagParser.parse(fullModelReplyText)
            Log.i(
                LOG_TAG,
                "Pointing: ${pointingParseResult.coordinate} \"${pointingParseResult.elementLabel}\"" +
                    if (pointingParseResult.isTaskFinished) " (task done)" else "",
            )

            val spokenReplyText = pointingParseResult.spokenText.ifBlank {
                when {
                    pointingParseResult.isTaskFinished -> "all done."
                    else -> pointingParseResult.elementLabel?.let { "right here, the $it." } ?: "hmm, i'm not sure."
                }
            }

            // A reply that points keeps the guided task going; anything else ends it.
            if (pointingParseResult.coordinate == null) endGuidedTask()

            // Text-only history, last ten exchanges, tag stripped: same as the Mac app.
            conversationHistory.addLast(ConversationExchange(userText, spokenReplyText))
            while (conversationHistory.size > MAXIMUM_REMEMBERED_EXCHANGES) conversationHistory.removeFirst()

            pointingParseResult.coordinate?.let { screenshotCoordinate ->
                val targetScreenPoint = ScreenshotToScreenCoordinateMapper.mapToScreen(
                    screenshotCoordinate = screenshotCoordinate,
                    screenshotWidthInPixels = capturedScreenFrame.screenshotWidthInPixels,
                    screenshotHeightInPixels = capturedScreenFrame.screenshotHeightInPixels,
                    screenWidthInPixels = capturedScreenFrame.screenWidthInPixels,
                    screenHeightInPixels = capturedScreenFrame.screenHeightInPixels,
                )
                buddyBubbleView?.isCursorAwayPointing = true
                cursorOverlayView?.flyCursorToTarget(
                    bubbleCenterScreenPoint = bubbleCenterOnScreen(),
                    targetScreenPoint = PointF(targetScreenPoint.x, targetScreenPoint.y),
                    elementLabel = pointingParseResult.elementLabel,
                )
            }

            buddyVoiceState = BuddyVoiceState.Speaking
            cursorOverlayView?.showCaption(spokenReplyText)
            clickyVoice.speak(spokenReplyText) {
                buddyVoiceState = BuddyVoiceState.Idle
                if (activeGuidedTask != null) {
                    // The caption is this step's instruction: keep it up until they do it.
                    armGuidedTaskIdleTimeout()
                } else {
                    scheduleCaptionHide(afterMillis = 3_000)
                    schedulePointingCursorReturn(afterMillis = 8_000)
                }
            }
        } catch (cancellationException: CancellationException) {
            throw cancellationException
        } catch (answerException: Exception) {
            Log.w(LOG_TAG, "Answer failed", answerException)
            endGuidedTask()
            buddyVoiceState = BuddyVoiceState.Idle
            showCaptionForAWhile(friendlyErrorCaption(answerException), visibleMillis = 6_000)
        }
    }

    /**
     * Clicky's own windows would show up in the screenshot (and confuse the
     * AI), so they are hidden for the instant the frame is taken.
     */
    private suspend fun captureScreenWithoutClicky(
        activeScreenCaptureSession: ScreenCaptureSession,
        maximumScreenSettleWaitMillis: Long,
    ): CapturedScreenFrame {
        buddyBubbleView?.visibility = View.INVISIBLE
        cursorOverlayView?.visibility = View.INVISIBLE
        // Let the hide reach the screen; captureFrame then waits for the screen to settle.
        delay(SCREEN_SETTLE_MILLIS)
        val clickyHiddenSinceUptimeMillis = SystemClock.uptimeMillis()
        try {
            return activeScreenCaptureSession.captureFrame(
                notBeforeUptimeMillis = clickyHiddenSinceUptimeMillis,
                maximumWaitMillis = maximumScreenSettleWaitMillis,
            )
        } finally {
            buddyBubbleView?.visibility = View.VISIBLE
            cursorOverlayView?.visibility = View.VISIBLE
        }
    }

    private fun friendlyErrorCaption(answerException: Exception): String = when (answerException) {
        is java.net.UnknownHostException -> "i couldn't reach your ai. is the phone online, and is the endpoint address right?"
        is java.net.SocketTimeoutException -> "your ai took too long to answer. try again, or pick a faster model."
        is VisionChatException -> "my ai said no: ${answerException.message?.take(160)}"
        else -> "something went wrong while i was thinking. try again?"
    }

    private fun interruptCurrentAnswer(endGuidedTask: Boolean = true) {
        // End the task first: stopSpeaking() runs the reply's finish callback, which looks at it.
        if (endGuidedTask) endGuidedTask()
        currentAnswerJob?.cancel()
        currentAnswerJob = null
        pushToTalkListener.cancel()
        clickyVoice.stopSpeaking()
        pendingCaptionHideJob?.cancel()
        pendingCursorReturnJob?.cancel()
        guidedTaskIdleTimeoutJob?.cancel()
        cursorOverlayView?.hideCaption()
        returnCursorToBubble()
        buddyVoiceState = BuddyVoiceState.Idle
    }

    private fun returnCursorToBubble() {
        val overlayView = cursorOverlayView ?: return
        if (!overlayView.isPointing) return
        overlayView.flyCursorBackToBubble(bubbleCenterOnScreen()) {
            buddyBubbleView?.isCursorAwayPointing = false
        }
    }

    private fun showCaptionForAWhile(captionText: String, visibleMillis: Long = 4_500) {
        cursorOverlayView?.showCaption(captionText)
        scheduleCaptionHide(visibleMillis)
    }

    private fun scheduleCaptionHide(afterMillis: Long) {
        pendingCaptionHideJob?.cancel()
        pendingCaptionHideJob = serviceScope.launch {
            delay(afterMillis)
            cursorOverlayView?.hideCaption()
        }
    }

    private fun schedulePointingCursorReturn(afterMillis: Long) {
        pendingCursorReturnJob?.cancel()
        pendingCursorReturnJob = serviceScope.launch {
            delay(afterMillis)
            returnCursorToBubble()
        }
    }

    // endregion

    // region Foreground notification

    private fun startForegroundWithNotification() {
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )

        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stopClickyPendingIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ClickyOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val ongoingNotification = Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(openAppPendingIntent)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(null, getString(R.string.notification_stop), stopClickyPendingIntent).build(),
            )
            .build()

        // The microphone type may only be claimed once the user has granted the microphone.
        val microphoneIsGranted =
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val foregroundServiceTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
            (if (microphoneIsGranted) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        startForeground(NOTIFICATION_ID, ongoingNotification, foregroundServiceTypes)
    }

    // endregion

    override fun onDestroy() {
        isShuttingDown = true
        mutableIsRunning.value = false
        serviceScope.cancel()
        pushToTalkListener.destroy()
        clickyVoice.shutdown()
        removeOverlayWindows()
        screenCaptureSession?.stop()
        screenCaptureSession = null
        super.onDestroy()
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    /** A multi-step task Clicky is walking the user through. */
    private class GuidedTask(val goal: String) {
        var finishedStepCount = 0
        val feedbackDuringTask = mutableListOf<String>()
    }

    companion object {
        private const val LOG_TAG = "Clicky"
        private const val ACTION_START = "dev.clicky.android.action.START"
        private const val ACTION_STOP = "dev.clicky.android.action.STOP"
        private const val EXTRA_PROJECTION_RESULT_CODE = "projection_result_code"
        private const val EXTRA_PROJECTION_RESULT_DATA = "projection_result_data"
        private const val NOTIFICATION_CHANNEL_ID = "clicky_running"
        private const val NOTIFICATION_ID = 1
        private const val MAXIMUM_REMEMBERED_EXCHANGES = 10
        private const val SCREEN_SETTLE_MILLIS = 60L
        private const val FIRST_ANSWER_SCREEN_SETTLE_MAXIMUM_MILLIS = 1_200L
        // After a tap the app may open a new screen, which takes longer to settle.
        private const val GUIDED_STEP_SCREEN_SETTLE_MAXIMUM_MILLIS = 2_000L
        private const val GUIDED_STEP_REACTION_MILLIS = 450L
        private const val GUIDED_TASK_IDLE_TIMEOUT_MILLIS = 120_000L

        private val mutableIsRunning = MutableStateFlow(false)

        /** Whether Clicky is currently on, for the setup screen's start/stop button. */
        val isRunning: StateFlow<Boolean> = mutableIsRunning.asStateFlow()

        /** Starts Clicky with the screen-sharing consent the user just gave. */
        fun start(context: Context, projectionResultCode: Int, projectionResultData: Intent) {
            val startIntent = Intent(context, ClickyOverlayService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_PROJECTION_RESULT_CODE, projectionResultCode)
                .putExtra(EXTRA_PROJECTION_RESULT_DATA, projectionResultData)
            context.startForegroundService(startIntent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ClickyOverlayService::class.java).setAction(ACTION_STOP))
        }
    }
}
