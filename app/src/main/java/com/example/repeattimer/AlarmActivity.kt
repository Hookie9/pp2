package com.example.repeattimer

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Full-screen alarm UI used by Android when the device is locked. */
class AlarmActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )
        window.statusBarColor = Color.rgb(17, 24, 39)
        window.navigationBarColor = Color.rgb(17, 24, 39)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(28), dp(28), dp(28))
            setBackgroundColor(Color.rgb(17, 24, 39))
        }
        root.addView(TextView(this).apply {
            text = "ВРЕМЯ ВЫШЛО"
            setTextColor(Color.WHITE)
            textSize = 32f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(-1, -2))
        root.addView(TextView(this).apply {
            text = "Сигнал будет звучать, пока ты не нажмёшь одну из кнопок."
            setTextColor(Color.LTGRAY)
            textSize = 17f
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(30))
        }, LinearLayout.LayoutParams(-1, -2))
        root.addView(makeButton("ОК — следующий цикл", Color.rgb(37, 99, 235)) {
            finishWithAction(TimerService.ACTION_OK)
        }, LinearLayout.LayoutParams(-1, dp(64)).apply { bottomMargin = dp(14) })
        root.addView(makeButton("СТОП", Color.rgb(55, 65, 81)) {
            finishWithAction(TimerService.ACTION_STOP)
        }, LinearLayout.LayoutParams(-1, dp(64)))

        setContentView(root)
    }

    private fun makeButton(label: String, color: Int, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 18f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener { action() }
        }

    private fun finishWithAction(action: String) {
        try {
            startForegroundService(Intent(this, TimerService::class.java).setAction(action))
        } finally {
            finish()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onBackPressed() {
        // Keep the alarm screen visible until the user explicitly chooses OK or Stop.
    }
}
