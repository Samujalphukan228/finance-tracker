package com.financetracker

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.math.BigDecimal

class PurposeOverlay(private val context: Context) {

    private val windowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var dismissAction: (() -> Unit)? = null
    private val autoHide = Runnable {
        val dismiss = dismissAction
        dismissAction = null
        hide()
        dismiss?.invoke()
    }
    private var root: View? = null

    var isShowing: Boolean = false
        private set

    fun show(
        amountPaise: Long,
        payee: String,
        title: String = "Payment recorded",
        onSave: (String) -> Unit,
        onSkip: () -> Unit,
        onDismiss: (() -> Unit)? = null,
    ) {
        if (isShowing) return
        val amount = BigDecimal(amountPaise).movePointLeft(2).toPlainString()

        val container = FrameLayout(context).apply {
            setBackgroundColor(Color.parseColor("#66000000"))
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = rounded(Color.WHITE, 18f)
            elevation = dp(10).toFloat()
        }

        val titleView = TextView(context).apply {
            text = title
            textSize = 13f
            setTextColor(Color.parseColor("#667085"))
        }

        val target = if (payee.isBlank() || payee.equals("Unknown", ignoreCase = true)) {
            ""
        } else {
            " to $payee"
        }

        val headline = TextView(context).apply {
            text = "₹$amount$target"
            textSize = 20f
            setTextColor(Color.parseColor("#101828"))
            setPadding(0, dp(6), 0, dp(10))
        }

        val hint = TextView(context).apply {
            text = "What was this payment for?"
            textSize = 14f
            setTextColor(Color.parseColor("#344054"))
        }

        val input = EditText(context).apply {
            this.hint = "e.g. groceries, petrol, rent"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
        }

        val chips = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }

        for (name in listOf("Food", "Travel", "Bills", "Shopping")) {
            val chip = TextView(context).apply {
                text = name
                textSize = 13f
                setTextColor(Color.parseColor("#155EEF"))
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = rounded(Color.parseColor("#EAF1FF"), 20f)
                setOnClickListener {
                    input.setText(name)
                    input.setSelection(name.length)
                }
            }
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(6) }
            chips.addView(chip, params)
        }

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(14), 0, 0)
        }

        val skip = Button(context).apply {
            text = "Skip"
            isAllCaps = false
            setTextColor(Color.parseColor("#475467"))
            setOnClickListener {
                hide()
                onSkip()
            }
        }

        val save = Button(context).apply {
            text = "Save"
            isAllCaps = false
            setOnClickListener {
                val purpose = input.text?.toString()?.trim().orEmpty()
                hide()
                onSave(purpose)
            }
        }

        actions.addView(skip)
        actions.addView(save)

        card.addView(titleView)
        card.addView(headline)
        card.addView(hint)
        card.addView(input)
        card.addView(chips)
        card.addView(actions)

        val cardParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM,
        ).apply {
            setMargins(dp(12), dp(12), dp(12), dp(24))
        }
        container.addView(card, cardParams)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }

        try {
            windowManager.addView(container, params)
        } catch (_: Exception) {
            return
        }

        root = container
        isShowing = true
        dismissAction = onDismiss
        handler.removeCallbacks(autoHide)
        handler.postDelayed(autoHide, 90_000)
        input.requestFocus()
        input.postDelayed({
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
                as? InputMethodManager
            imm?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }, 250)
    }

    fun hide() {
        handler.removeCallbacks(autoHide)
        dismissAction = null
        val view = root ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        }
        root = null
        isShowing = false
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusDp * context.resources.displayMetrics.density
        }
}
