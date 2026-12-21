package com.example.repeattimer

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var statusText: TextView
    private lateinit var countdownText: TextView
    private lateinit var minutesEdit: EditText
    private lateinit var secondsEdit: EditText
    private lateinit var primaryButton: Button
    private lateinit var stopButton: Button
    private lateinit var notifHint: TextView
    private lateinit var overlayHint: TextView
    private lateinit var fullscreenHint: TextView
    private lateinit var batteryHint: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        statusText = findViewById(R.id.statusText)
        countdownText = findViewById(R.id.countdownText)
        minutesEdit = findViewById(R.id.minutesEdit)
        secondsEdit = findViewById(R.id.secondsEdit)
        primaryButton = findViewById(R.id.primaryButton)
        stopButton = findViewById(R.id.stopButton)
        notifHint = findViewById(R.id.notifHint)
        overlayHint = findViewById(R.id.overlayHint)
        fullscreenHint = findViewById(R.id.fullscreenHint)
        batteryHint = findViewById(R.id.batteryHint)

        val sec = TimerPrefs.intervalSec(this)
        minutesEdit.setText((sec / 60).toString())
        secondsEdit.setText((sec % 60).toString())

        primaryButton.setOnClickListener {
            if (TimerPrefs.state(this) == TimerPrefs.WAITING) {
                send(TimerService.ACTION_OK)
            } else {
                startTimer()
            }
        }
        stopButton.setOnClickListener { send(TimerService.ACTION_STOP) }
        notifHint.setOnClickListener { openNotificationSettings() }
        overlayHint.setOnClickListener { openOverlaySettings() }
        fullscreenHint.setOnClickListener { openFullScreenSettings() }
        batteryHint.setOnClickListener { requestIgnoreBatteryOptimizations() }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        if (TimerPrefs.state(this) != TimerPrefs.IDLE) {
            send(TimerService.ACTION_RESTORE)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshHints()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    private fun startTimer() {
        val sec = inputSeconds()
        if (sec < TimerPrefs.MIN_INTERVAL_SEC) {
            Toast.makeText(this, "Минимум ${TimerPrefs.MIN_INTERVAL_SEC} секунд", Toast.LENGTH_SHORT).show()
            return
        }
        minutesEdit.setText((sec / 60).toString())
        secondsEdit.setText((sec % 60).toString())
        TimerPrefs.setIntervalSec(this, sec)
        currentFocus?.let { view ->
            getSystemService(InputMethodManager::class.java)
                .hideSoftInputFromWindow(view.windowToken, 0)
            view.clearFocus()
        }
        send(TimerService.ACTION_START, sec)
    }

    private fun send(action: String, intervalSec: Int? = null) {
        val intent = Intent(this, TimerService::class.java).setAction(action)
        if (intervalSec != null) intent.putExtra(TimerService.EXTRA_INTERVAL_SEC, intervalSec)
        try {
            startForegroundService(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось запустить таймер: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun inputSeconds(): Int {
        val minutes = minutesEdit.text.toString().toIntOrNull() ?: 0
        val seconds = secondsEdit.text.toString().toIntOrNull() ?: 0
        return minutes * 60 + seconds
    }

    private fun render() {
        val state = TimerPrefs.state(this)
        val idle = state == TimerPrefs.IDLE
        minutesEdit.isEnabled = idle
        secondsEdit.isEnabled = idle
        when (state) {
            TimerPrefs.RUNNING -> {
                val end = TimerPrefs.endWall(this)
                val leftMs = maxOf(0L, end - System.currentTimeMillis())
                setText(countdownText, Fmt.clock((leftMs + 999) / 1000))
                setText(statusText, "Идёт цикл · сработает в ${timeOfDay(end)}")
                primaryButton.visibility = View.GONE
                stopButton.visibility = View.VISIBLE
            }

            TimerPrefs.WAITING -> {
                setText(countdownText, Fmt.clock(0))
                setText(statusText, "Таймер сработал — нажми «ОК»")
                primaryButton.text = "ОК"
                primaryButton.visibility = View.VISIBLE
                stopButton.visibility = View.VISIBLE
            }

            else -> {
                setText(countdownText, Fmt.clock(inputSeconds().toLong()))
                setText(statusText, "Остановлен")
                primaryButton.text = "Старт"
                primaryButton.visibility = View.VISIBLE
                stopButton.visibility = View.GONE
            }
        }
    }

    private fun setText(view: TextView, value: String) {
        if (view.text.toString() != value) view.text = value
    }

    private fun timeOfDay(ms: Long): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))

    // ---------------------------------------------------------------- access hints

    private fun refreshHints() {
        val notificationManager = getSystemService(NotificationManager::class.java)
        notifHint.visibility = if (notificationManager.areNotificationsEnabled()) View.GONE else View.VISIBLE

        overlayHint.visibility = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            !Settings.canDrawOverlays(this)
        ) View.VISIBLE else View.GONE

        fullscreenHint.visibility = if (Build.VERSION.SDK_INT >= 34 &&
            !notificationManager.canUseFullScreenIntent()
        ) View.VISIBLE else View.GONE

        val powerManager = getSystemService(PowerManager::class.java)
        batteryHint.visibility = if (powerManager.isIgnoringBatteryOptimizations(packageName)) {
            View.GONE
        } else {
            View.VISIBLE
        }
    }

    private fun openNotificationSettings() {
        startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        )
    }

    private fun openOverlaySettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    private fun openFullScreenSettings() {
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
                        .setData(Uri.parse("package:$packageName"))
                )
            } catch (_: Exception) {
                openNotificationSettings()
            }
        } else {
            openNotificationSettings()
        }
    }

    private fun requestIgnoreBatteryOptimizations() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}
