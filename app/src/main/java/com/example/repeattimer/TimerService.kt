package com.example.repeattimer

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Foreground service for the repeating timer.
 * The alarm sound is played in a loop until the user presses OK or Stop.
 * When overlay permission is granted, an interactive screen is shown above other apps.
 * A full-screen alarm notification is used as the lock-screen fallback.
 */
class TimerService : Service() {
    companion object {
        const val ACTION_START = "com.example.repeattimer.START"
        const val ACTION_OK = "com.example.repeattimer.OK"
        const val ACTION_STOP = "com.example.repeattimer.STOP"
        const val ACTION_FIRE = "com.example.repeattimer.FIRE"
        const val ACTION_RESTORE = "com.example.repeattimer.RESTORE"
        const val EXTRA_INTERVAL_SEC = "interval_sec"

        private const val CH_RUNNING = "timer_running"
        // New channel ID: Android preserves the user's settings for existing notification channels.
        private const val CH_ALERT = "timer_alarm_v2"
        private const val ID_ONGOING = 1
        private const val ID_ALERT = 2

        private const val REQ_OPEN = 10
        private const val REQ_OK = 11
        private const val REQ_STOP = 12
        private const val REQ_FIRE = 13
        private const val REQ_REFRESH = 14
        private const val REQ_ALARM_ACTIVITY = 15
    }

    private lateinit var nm: NotificationManager
    private lateinit var am: AlarmManager
    private lateinit var wm: WindowManager
    private var alarmPlayer: MediaPlayer? = null
    private var overlayView: View? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NotificationManager::class.java)
        am = getSystemService(AlarmManager::class.java)
        wm = getSystemService(WindowManager::class.java)
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val saved = TimerPrefs.intervalSec(this)
                val sec = intent.getIntExtra(EXTRA_INTERVAL_SEC, saved)
                TimerPrefs.setIntervalSec(this, sec)
                beginCycle()
            }

            ACTION_OK -> {
                if (TimerPrefs.state(this) == TimerPrefs.WAITING) beginCycle()
            }

            ACTION_FIRE -> {
                if (TimerPrefs.state(this) == TimerPrefs.RUNNING) onFire()
            }

            ACTION_STOP -> stopAll()
            else -> restore()
        }

        // startForeground() must be called after startForegroundService(), including stop requests.
        val state = TimerPrefs.state(this)
        startFg(buildOngoing(state))
        if (state == TimerPrefs.IDLE) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    // ---------------------------------------------------------------- timer cycle

    /** Starts the next interval from the current moment. */
    private fun beginCycle() {
        stopAlarmSound()
        removeOverlay()
        nm.cancel(ID_ALERT)
        val end = System.currentTimeMillis() + TimerPrefs.intervalSec(this) * 1000L
        TimerPrefs.setRunning(this, end)
        scheduleAlarm(end)
    }

    /** The interval expired: keep ringing and wait for OK/Stop. */
    private fun onFire() {
        TimerPrefs.setWaiting(this)
        startAlarmSound()
        showOverlayIfAllowed()
        nm.notify(ID_ALERT, buildAlert())
    }

    private fun stopAll() {
        am.cancel(firePendingIntent())
        stopAlarmSound()
        removeOverlay()
        nm.cancel(ID_ALERT)
        TimerPrefs.setIdle(this)
    }

    /** Restore persisted timer state after a service/process restart. */
    private fun restore() {
        when (TimerPrefs.state(this)) {
            TimerPrefs.RUNNING -> {
                val end = TimerPrefs.endWall(this)
                if (end <= System.currentTimeMillis()) onFire() else scheduleAlarm(end)
            }
            TimerPrefs.WAITING -> {
                startAlarmSound()
                showOverlayIfAllowed()
                nm.notify(ID_ALERT, buildAlert())
            }
        }
    }

    private fun scheduleAlarm(endWall: Long) {
        val delay = maxOf(0L, endWall - System.currentTimeMillis())
        val trigger = SystemClock.elapsedRealtime() + delay
        val pi = firePendingIntent()
        val exactAllowed = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        try {
            if (exactAllowed) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi)
            }
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi)
        }
    }

    // ---------------------------------------------------------------- alarm sound

    /** Plays the phone's default alarm sound continuously, independent of notification volume. */
    private fun startAlarmSound() {
        if (alarmPlayer != null) return

        val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: Settings.System.DEFAULT_ALARM_ALERT_URI

        try {
            val player = MediaPlayer()
            alarmPlayer = player
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            player.isLooping = true
            player.setOnPreparedListener { prepared ->
                if (alarmPlayer === prepared) prepared.start() else prepared.release()
            }
            player.setOnErrorListener { failedPlayer, _, _ ->
                if (alarmPlayer === failedPlayer) alarmPlayer = null
                try { failedPlayer.release() } catch (_: Exception) { }
                true
            }
            player.setDataSource(this, alarmUri)
            player.prepareAsync()
        } catch (_: Exception) {
            stopAlarmSound()
        }
    }

    private fun stopAlarmSound() {
        val player = alarmPlayer
        alarmPlayer = null
        if (player != null) {
            try {
                if (player.isPlaying) player.stop()
            } catch (_: Exception) { }
            try { player.release() } catch (_: Exception) { }
        }
    }

    // ---------------------------------------------------------------- overlay over other apps

    private fun showOverlayIfAllowed() {
        if (overlayView != null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        if (!Settings.canDrawOverlays(this)) return

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(28), dp(28), dp(28))
            setBackgroundColor(Color.rgb(17, 24, 39))
            isClickable = true
            isFocusableInTouchMode = true
        }

        val title = TextView(this).apply {
            text = "ВРЕМЯ ВЫШЛО"
            setTextColor(Color.WHITE)
            textSize = 30f
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val message = TextView(this).apply {
            text = "Нажми «ОК», чтобы запустить следующий цикл, или «Стоп», чтобы завершить таймер."
            setTextColor(Color.LTGRAY)
            textSize = 17f
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(30))
        }
        root.addView(title, LinearLayout.LayoutParams(-1, -2))
        root.addView(message, LinearLayout.LayoutParams(-1, -2))
        root.addView(overlayButton("ОК — следующий цикл", Color.rgb(37, 99, 235)) {
            dispatchServiceAction(ACTION_OK)
        }, LinearLayout.LayoutParams(-1, dp(64)).apply { bottomMargin = dp(14) })
        root.addView(overlayButton("СТОП", Color.rgb(55, 65, 81)) {
            dispatchServiceAction(ACTION_STOP)
        }, LinearLayout.LayoutParams(-1, dp(64)))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        try {
            wm.addView(root, params)
            overlayView = root
        } catch (_: Exception) {
            overlayView = null
        }
    }

    private fun overlayButton(label: String, color: Int, action: () -> Unit): Button =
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

    private fun removeOverlay() {
        val view = overlayView ?: return
        overlayView = null
        try { wm.removeView(view) } catch (_: Exception) { }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun dispatchServiceAction(action: String) {
        val i = Intent(this, TimerService::class.java).setAction(action)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
    }

    // ---------------------------------------------------------------- notifications

    private fun createChannels() {
        val running = NotificationChannel(
            CH_RUNNING,
            "Таймер идёт",
            NotificationManager.IMPORTANCE_LOW
        ).apply { setShowBadge(false) }
        nm.createNotificationChannel(running)

        // The ringtone is played by MediaPlayer in USAGE_ALARM mode, so the notification
        // itself is silent and does not play a second, short sound.
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val alert = NotificationChannel(
            CH_ALERT,
            "Будильник таймера",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            setSound(null, attrs)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 700, 300, 700, 300, 700)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setShowBadge(false)
        }
        nm.createNotificationChannel(alert)
    }

    private fun buildOngoing(state: Int): Notification {
        val sec = TimerPrefs.intervalSec(this)
        val b = Notification.Builder(this, CH_RUNNING)
            .setSmallIcon(R.drawable.ic_stat_timer)
            .setContentIntent(openAppPendingIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setDeleteIntent(servicePendingIntent(ACTION_RESTORE, REQ_REFRESH))

        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        when (state) {
            TimerPrefs.RUNNING -> {
                val end = TimerPrefs.endWall(this)
                b.setContentTitle("Таймер · каждые ${Fmt.interval(sec)}")
                    .setContentText("Сработает в ${timeOfDay(end)}")
                    .setWhen(end)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
                    .setChronometerCountDown(true)
                    .addAction(stopAction())
            }

            TimerPrefs.WAITING -> {
                b.setContentTitle("Таймер сработал")
                    .setContentText("Нажми «ОК» — сразу пойдёт следующий цикл (${Fmt.interval(sec)})")
                    .setShowWhen(false)
                    .addAction(okAction())
                    .addAction(stopAction())
            }

            else -> b.setContentTitle("Таймер остановлен").setShowWhen(false)
        }
        return b.build()
    }

    private fun buildAlert(): Notification =
        Notification.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_timer)
            .setContentTitle("Таймер сработал")
            .setContentText("Сигнал будет звучать, пока ты не нажмёшь «ОК» или «Стоп»")
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(alarmActivityPendingIntent())
            .setFullScreenIntent(alarmActivityPendingIntent(), true)
            .setOngoing(true)
            .addAction(okAction())
            .addAction(stopAction())
            .build()

    private fun startFg(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID_ONGOING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID_ONGOING, notification)
        }
    }

    // ---------------------------------------------------------------- PendingIntent helpers

    private fun okAction() = makeAction("ОК", ACTION_OK, REQ_OK)
    private fun stopAction() = makeAction("Стоп", ACTION_STOP, REQ_STOP)

    private fun makeAction(title: String, action: String, requestCode: Int): Notification.Action =
        Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat_timer),
            title,
            servicePendingIntent(action, requestCode)
        ).build()

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getForegroundService(
            this,
            requestCode,
            Intent(this, TimerService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun firePendingIntent(): PendingIntent = servicePendingIntent(ACTION_FIRE, REQ_FIRE)

    private fun openAppPendingIntent(): PendingIntent =
        PendingIntent.getActivity(
            this,
            REQ_OPEN,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun alarmActivityPendingIntent(): PendingIntent =
        PendingIntent.getActivity(
            this,
            REQ_ALARM_ACTIVITY,
            Intent(this, AlarmActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun timeOfDay(ms: Long): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))

    override fun onDestroy() {
        stopAlarmSound()
        removeOverlay()
        super.onDestroy()
    }
}
