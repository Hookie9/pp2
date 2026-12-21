package com.example.repeattimer

import android.content.Context
import java.util.Locale

/**
 * Общее состояние таймера. Пишет сервис, читает экран.
 * Хранится в SharedPreferences, поэтому переживает перезапуск процесса.
 */
object TimerPrefs {
    const val IDLE = 0      // остановлен
    const val RUNNING = 1   // идёт отсчёт
    const val WAITING = 2   // сработал, ждёт нажатия «ОК»

    const val DEFAULT_INTERVAL_SEC = 15 * 60
    const val MIN_INTERVAL_SEC = 5

    private const val FILE = "timer_prefs"
    private const val KEY_STATE = "state"
    private const val KEY_END = "end_wall"
    private const val KEY_INTERVAL = "interval_sec"

    private fun sp(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun state(c: Context): Int = sp(c).getInt(KEY_STATE, IDLE)

    /** Когда сработает текущий цикл (мс, System.currentTimeMillis). */
    fun endWall(c: Context): Long = sp(c).getLong(KEY_END, 0L)

    /** Последний выбранный интервал в секундах — запоминается между запусками. */
    fun intervalSec(c: Context): Int = sp(c).getInt(KEY_INTERVAL, DEFAULT_INTERVAL_SEC)

    fun setIntervalSec(c: Context, sec: Int) {
        sp(c).edit().putInt(KEY_INTERVAL, sec).apply()
    }

    fun setRunning(c: Context, endWall: Long) {
        sp(c).edit().putInt(KEY_STATE, RUNNING).putLong(KEY_END, endWall).apply()
    }

    fun setWaiting(c: Context) {
        sp(c).edit().putInt(KEY_STATE, WAITING).apply()
    }

    fun setIdle(c: Context) {
        sp(c).edit().putInt(KEY_STATE, IDLE).apply()
    }
}

object Fmt {
    /** 905 -> "15:05", 3725 -> "1:02:05" */
    fun clock(totalSec: Long): String {
        val s = if (totalSec < 0) 0L else totalSec
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        } else {
            String.format(Locale.US, "%02d:%02d", m, sec)
        }
    }

    /** 900 -> "15 мин", 90 -> "1 мин 30 с", 30 -> "30 с" */
    fun interval(sec: Int): String = when {
        sec < 60 -> "$sec с"
        sec % 60 == 0 -> "${sec / 60} мин"
        else -> "${sec / 60} мин ${sec % 60} с"
    }
}
