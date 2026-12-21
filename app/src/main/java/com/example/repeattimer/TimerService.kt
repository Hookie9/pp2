package com.example.repeattimer

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Foreground-сервис: держит процесс живым и показывает таймер в шторке.
 * Сам сигнал ставится через AlarmManager, поэтому срабатывает точно,
 * даже когда экран выключен.
 *
 * Цикл: START -> RUNNING -> (будильник FIRE) -> WAITING -> «ОК» -> RUNNING -> ... -> «Стоп».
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
        private const val CH_ALERT = "timer_alert_v1"
        private const val ID_ONGOING = 1
        private const val ID_ALERT = 2

        private const val REQ_OPEN = 10
        private const val REQ_OK = 11
        private const val REQ_STOP = 12
        private const val REQ_FIRE = 13
        private const val REQ_REFRESH = 14
    }

    private lateinit var nm: NotificationManager
    private lateinit var am: AlarmManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NotificationManager::class.java)
        am = getSystemService(AlarmManager::class.java)
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val saved = TimerPrefs.intervalSec(this)
                val sec = intent?.getIntExtra(EXTRA_INTERVAL_SEC, saved) ?: saved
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

            else -> restore() // ACTION_RESTORE или перезапуск сервиса системой
        }

        // После startForegroundService() startForeground() нужно вызвать в любом случае,
        // в том числе когда мы сразу останавливаемся.
        val state = TimerPrefs.state(this)
        startFg(buildOngoing(state))

        if (state == TimerPrefs.IDLE) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    // ---------------------------------------------------------------- логика цикла

    /** Запускает новый цикл: отсчёт идёт с этого момента. */
    private fun beginCycle() {
        nm.cancel(ID_ALERT)
        val end = System.currentTimeMillis() + TimerPrefs.intervalSec(this) * 1000L
        TimerPrefs.setRunning(this, end)
        scheduleAlarm(end)
    }

    /** Время вышло: сигнал + ждём «ОК». Следующий цикл сам не начнётся. */
    private fun onFire() {
        TimerPrefs.setWaiting(this)
        nm.notify(ID_ALERT, buildAlert())
    }

    private fun stopAll() {
        am.cancel(firePendingIntent())
        nm.cancel(ID_ALERT)
        TimerPrefs.setIdle(this)
    }

    /** Сервис перезапущен системой или открыто приложение: подтягиваем состояние из prefs. */
    private fun restore() {
        when (TimerPrefs.state(this)) {
            TimerPrefs.RUNNING -> {
                val end = TimerPrefs.endWall(this)
                if (end <= System.currentTimeMillis()) onFire() else scheduleAlarm(end)
            }
            else -> Unit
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
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pi)
        }
    }

    // ---------------------------------------------------------------- уведомления

    private fun createChannels() {
        // Тихое постоянное уведомление с обратным отсчётом
        val running = NotificationChannel(CH_RUNNING, "Таймер идёт", NotificationManager.IMPORTANCE_LOW)
        running.setShowBadge(false)
        nm.createNotificationChannel(running)

        // Сигнал: звук + вибрация. Звук идёт по каналу «будильник», поэтому слышен
        // и при выключенном звуке уведомлений.
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val alert = NotificationChannel(CH_ALERT, "Сигнал таймера", NotificationManager.IMPORTANCE_HIGH)
        alert.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), attrs)
        alert.enableVibration(true)
        alert.vibrationPattern = longArrayOf(0, 500, 250, 500, 250, 500)
        alert.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        alert.setShowBadge(false)
        nm.createNotificationChannel(alert)
    }

    private fun buildOngoing(state: Int): Notification {
        val sec = TimerPrefs.intervalSec(this)
        val b = Notification.Builder(this, CH_RUNNING)
            .setSmallIcon(R.drawable.ic_stat_timer)
            .setContentIntent(openAppPendingIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            // Android 14+ позволяет смахнуть такое уведомление — тогда возвращаем его на место
            .setDeleteIntent(servicePendingIntent(ACTION_RESTORE, REQ_REFRESH))
        if (Build.VERSION.SDK_INT >= 31) {
            // показать сразу, а не через 10 секунд
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }

        when (state) {
            TimerPrefs.RUNNING -> {
                val end = TimerPrefs.endWall(this)
                b.setContentTitle("Таймер · каждые ${Fmt.interval(sec)}")
                    .setContentText("Сработает в ${timeOfDay(end)}")
                    // системный обратный отсчёт — тикает сам, без обновлений от нас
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

            else -> {
                b.setContentTitle("Таймер остановлен").setShowWhen(false)
            }
        }
        return b.build()
    }

    private fun buildAlert(): Notification =
        Notification.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat_timer)
            .setContentTitle("Таймер сработал")
            .setContentText("Нажми «ОК» — начнётся следующий цикл")
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openAppPendingIntent())
            // Уведомление-сигнал убирается само; кнопка «ОК» остаётся в постоянном уведомлении.
            .setTimeoutAfter(15_000)
            .addAction(okAction())
            .addAction(stopAction())
            .build()

    private fun startFg(n: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ID_ONGOING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ID_ONGOING, n)
        }
    }

    // ---------------------------------------------------------------- PendingIntent'ы

    private fun okAction() = makeAction("ОК", ACTION_OK, REQ_OK)

    private fun stopAction() = makeAction("Стоп", ACTION_STOP, REQ_STOP)

    private fun makeAction(title: String, action: String, req: Int): Notification.Action =
        Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_stat_timer),
            title,
            servicePendingIntent(action, req)
        ).build()

    private fun servicePendingIntent(action: String, req: Int): PendingIntent =
        PendingIntent.getForegroundService(
            this,
            req,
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

    private fun timeOfDay(ms: Long): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))
}
