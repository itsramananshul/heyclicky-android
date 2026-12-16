package dev.clicky.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * A small "ask clicky" box over the current app, for when talking out loud
 * isn't an option. It is the only Clicky window that takes keyboard focus,
 * and only while it is open.
 */
class TypeQuestionPanel(
    private val context: Context,
    private val windowManager: WindowManager,
) {
    private var panelRootView: FrameLayout? = null

    val isShowing: Boolean
        get() = panelRootView != null

    @SuppressLint("ClickableViewAccessibility")
    fun show(onQuestionSubmitted: (String) -> Unit) {
        if (panelRootView != null) return

        val questionEditText = EditText(context).apply {
            hint = "ask clicky about this screen…"
            setHintTextColor(Color.parseColor("#8A8A8E"))
            setTextColor(Color.parseColor("#111111"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            background = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            isSingleLine = true
            setPadding(dp(16), dp(12), dp(8), dp(12))
        }

        // Android fires the "send" action for both the key press and its release,
        // so a single Enter would otherwise ask the same question twice.
        var questionWasSubmitted = false

        fun submitTypedQuestion() {
            val typedQuestion = questionEditText.text.toString().trim()
            if (typedQuestion.isEmpty() || questionWasSubmitted) return
            questionWasSubmitted = true
            dismiss()
            onQuestionSubmitted(typedQuestion)
        }

        questionEditText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitTypedQuestion()
                true
            } else {
                false
            }
        }

        val askPillButton = TextView(context).apply {
            text = "ask"
            setTextColor(Color.parseColor("#0A0A0A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(8), dp(18), dp(8))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#C4E1FF"), Color.parseColor("#7DB8FF"), Color.parseColor("#4E9AF5")),
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.parseColor("#3A4F7A"))
            }
            setOnClickListener { submitTypedQuestion() }
        }

        val panelCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.parseColor("#DADADF"))
            }
            elevation = dp(10).toFloat()
            addView(questionEditText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(askPillButton)
        }

        val newPanelRootView = object : FrameLayout(context) {
            override fun dispatchKeyEvent(keyEvent: KeyEvent): Boolean {
                if (keyEvent.keyCode == KeyEvent.KEYCODE_BACK && keyEvent.action == KeyEvent.ACTION_UP) {
                    dismiss()
                    return true
                }
                return super.dispatchKeyEvent(keyEvent)
            }
        }.apply {
            setPadding(dp(12), dp(12), dp(12), dp(12))
            addView(panelCard)
            // Tapping anywhere else on the phone closes the box.
            setOnTouchListener { _, motionEvent ->
                if (motionEvent.actionMasked == MotionEvent.ACTION_OUTSIDE) dismiss()
                false
            }
        }

        val panelLayoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
            // Sit above the keyboard and the navigation bar.
            fitInsetsTypes = WindowInsets.Type.ime() or WindowInsets.Type.systemBars()
            title = "Clicky question box"
        }

        windowManager.addView(newPanelRootView, panelLayoutParams)
        panelRootView = newPanelRootView
        questionEditText.requestFocus()
        questionEditText.post { questionEditText.windowInsetsController?.show(WindowInsets.Type.ime()) }
    }

    fun dismiss() {
        val currentPanelRootView = panelRootView ?: return
        panelRootView = null
        context.getSystemService(InputMethodManager::class.java)
            .hideSoftInputFromWindow(currentPanelRootView.windowToken, 0)
        windowManager.removeView(currentPanelRootView)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics).toInt()
}
