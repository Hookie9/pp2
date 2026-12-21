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
        batteryHint = findViewById(R.id.batteryHint)

        // Запоминаем интервал: показываем последний использованный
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
        batteryHint.setOnClickListener { requestIgnoreBatteryOptimizations() }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        // Если таймер уже шёл (например, процесс был убит) — поднимаем сервис заново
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

    // ---------------------------------------------------------------- действия

    private fun startTimer() {
        val sec = inputSeconds()
        if (sec < TimerPrefs.MIN_INTERVAL_SEC) {
            Toast.makeText(this, "Минимум ${TimerPrefs.MIN_INTERVAL_SEC} секунд", Toast.LENGTH_SHORT).show()
            return
        }
        // нормализуем ввод: 0 мин 90 с -> 1 мин 30 с
        minutesEdit.setText((sec / 60).toString())
        secondsEdit.setText((sec % 60).toString())
        TimerPrefs.setIntervalSec(this, sec)

        currentFocus?.let { v ->
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0)
            v.clearFocus()
        }
        send(TimerService.ACTION_START, sec)
    }

    private fun send(action: String, intervalSec: Int? = null) {
        val i = Intent(this, TimerService::class.java).setAction(action)
        if (intervalSec != null) i.putExtra(TimerService.EXTRA_INTERVAL_SEC, intervalSec)
        try {
            startForegroundService(i)
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось запустить таймер: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun inputSeconds(): Int {
        val m = minutesEdit.text.toString().toIntOrNull() ?: 0
        val s = secondsEdit.text.toString().toIntOrNull() ?: 0
        return m * 60 + s
    }

    // ---------------------------------------------------------------- отрисовка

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

    private fun setText(tv: TextView, s: String) {
        if (tv.text.toString() != s) tv.text = s
    }

    private fun timeOfDay(ms: Long): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))

    // ---------------------------------------------------------------- подсказки

    private fun refreshHints() {
        val nm = getSystemService(NotificationManager::class.java)
        notifHint.visibility = if (nm.areNotificationsEnabled()) View.GONE else View.VISIBLE

        val pm = getSystemService(PowerManager::class.java)
        batteryHint.visibility = if (pm.isIgnoringBatteryOptimizations(packageName)) View.GONE else View.VISIBLE
    }

    private fun openNotificationSettings() {
        val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        startActivity(i)
    }

    private fun requestIgnoreBatteryOptimizations() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}
