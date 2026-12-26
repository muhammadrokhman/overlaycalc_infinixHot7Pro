package com.emrobinso.overlaycalc

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.PowerManager
import android.media.RingtoneManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * Alarm: disimpan di SharedPreferences (JSON), dijadwalkan lewat AlarmManager.setAlarmClock
 * (muncul ikon alarm di status bar). Android 12+ mewajibkan izin alarm tepat
 * (SCHEDULE_EXACT_ALARM di 12, USE_EXACT_ALARM di 13+).
 */
object Alarms {
    const val ACTION_RING = "com.emrobinso.overlaycalc.ALARM_RING"
    const val ACTION_STOP = "com.emrobinso.overlaycalc.ALARM_STOP"
    private const val KEY = "alarms_json"
    private const val CHANNEL = "alarm"

    /** ID khusus untuk tes alarm; tidak disimpan di daftar alarm. */
    const val TEST_ID = 999_001

    class Alarm(val id: Int, var at: Long, val label: String, val daily: Boolean, var on: Boolean)

    @Synchronized
    fun list(ctx: Context): MutableList<Alarm> {
        val out = ArrayList<Alarm>()
        try {
            val raw = Prefs.sp(ctx).getString(KEY, "") ?: ""
            if (raw.isNotEmpty()) {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    out.add(Alarm(o.getInt("id"), o.getLong("at"), o.optString("label", ""), o.optBoolean("daily", false), o.optBoolean("on", true)))
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    @Synchronized
    private fun save(ctx: Context, l: List<Alarm>) {
        val arr = JSONArray()
        for (a in l) {
            arr.put(JSONObject().put("id", a.id).put("at", a.at).put("label", a.label).put("daily", a.daily).put("on", a.on))
        }
        Prefs.sp(ctx).edit().putString(KEY, arr.toString()).apply()
    }

    private fun mgr(ctx: Context) = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun ringIntent(ctx: Context, id: Int): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java)
        i.action = ACTION_RING
        i.putExtra("id", id)
        return PendingIntent.getBroadcast(ctx, id, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun openIntent(ctx: Context): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
        return PendingIntent.getActivity(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** Pesan error penjadwalan terakhir; null bila berhasil. Dibaca UI agar kegagalan tampil. */
    @Volatile
    var lastError: String? = null
        private set

    private fun schedule(ctx: Context, a: Alarm): Boolean {
        return try {
            mgr(ctx).setAlarmClock(AlarmManager.AlarmClockInfo(a.at, openIntent(ctx)), ringIntent(ctx, a.id))
            lastError = null
            true
        } catch (e: Throwable) {
            lastError = "${e.javaClass.simpleName}: ${e.message ?: "tanpa rincian"}"
            false
        }
    }

    /** Status izin alarm tepat (Android 12+). Wajib untuk setAlarmClock. */
    fun exactOk(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || mgr(ctx).canScheduleExactAlarms()

    /** Status pengecualian baterai; true bila app tidak dibatasi. */
    fun batteryOk(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    /** Tes alarm: berbunyi 10 detik lagi, tanpa menyentuh alarm yang tersimpan. Null bila berhasil. */
    @Synchronized
    fun testRing(ctx: Context): String? {
        val at = System.currentTimeMillis() + 10_000L
        return try {
            mgr(ctx).setAlarmClock(AlarmManager.AlarmClockInfo(at, openIntent(ctx)), ringIntent(ctx, TEST_ID))
            null
        } catch (e: Throwable) {
            "Tes gagal: ${e.javaClass.simpleName}: ${e.message ?: "tanpa rincian"}"
        }
    }

    private fun cancelSchedule(ctx: Context, id: Int) {
        try {
            mgr(ctx).cancel(ringIntent(ctx, id))
        } catch (e: Exception) {
        }
    }

    /** Waktu berikutnya untuk jam:menit (hari ini bila belum lewat, selain itu besok). */
    fun nextTimeOfDay(hour: Int, minute: Int): Long {
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, hour)
        c.set(Calendar.MINUTE, minute)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        if (c.timeInMillis <= System.currentTimeMillis()) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    @Synchronized
    fun add(ctx: Context, at: Long, label: String, daily: Boolean): Alarm {
        val l = list(ctx)
        var id = (System.currentTimeMillis() % 1_000_000_000L).toInt()
        while (l.any { it.id == id }) id++
        val a = Alarm(id, at, label, daily, true)
        l.add(a)
        save(ctx, l)
        schedule(ctx, a)
        return a
    }

    @Synchronized
    fun setOn(ctx: Context, id: Int, on: Boolean) {
        val l = list(ctx)
        val a = l.firstOrNull { it.id == id } ?: return
        a.on = on
        if (on) {
            if (a.at <= System.currentTimeMillis()) {
                if (a.daily) a.at = advance(a.at) else a.at = System.currentTimeMillis() + 60_000L
            }
            schedule(ctx, a)
        } else {
            cancelSchedule(ctx, id)
        }
        save(ctx, l)
    }

    @Synchronized
    fun remove(ctx: Context, id: Int) {
        val l = list(ctx)
        cancelSchedule(ctx, id)
        l.removeAll { it.id == id }
        save(ctx, l)
    }

    private fun advance(at: Long): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = at
        val now = System.currentTimeMillis()
        while (c.timeInMillis <= now) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    /** Jadwalkan ulang semua alarm aktif (setelah boot). */
    @Synchronized
    fun rescheduleAll(ctx: Context) {
        val l = list(ctx)
        val now = System.currentTimeMillis()
        var changed = false
        for (a in l) {
            if (!a.on) continue
            if (a.at <= now) {
                if (a.daily) {
                    a.at = advance(a.at)
                } else {
                    a.on = false
                    changed = true
                    continue
                }
                changed = true
            }
            schedule(ctx, a)
        }
        if (changed) save(ctx, l)
    }

    private fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val ch = NotificationChannel(CHANNEL, "Alarm", NotificationManager.IMPORTANCE_HIGH)
        ch.setSound(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        ch.enableVibration(true)
        ch.vibrationPattern = longArrayOf(0, 600, 400, 600, 400, 600)
        ch.setBypassDnd(true)
        nm.createNotificationChannel(ch)
    }

    /** Dipanggil saat alarm berbunyi. */
    fun ring(ctx: Context, id: Int) {
        val l = list(ctx)
        val a = l.firstOrNull { it.id == id }
        val label = a?.label ?: if (id == TEST_ID) "Tes alarm" else ""
        if (a != null) {
            if (a.daily) {
                a.at = advance(a.at)
                schedule(ctx, a)
            } else {
                a.on = false
            }
            save(ctx, l)
        }
        try {
            ensureChannel(ctx)
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val stop = Intent(ctx, AlarmReceiver::class.java)
            stop.action = ACTION_STOP
            stop.putExtra("id", id)
            val stopPi = PendingIntent.getBroadcast(ctx, id + 1, stop, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_calc)
                .setContentTitle("⏰ Alarm")
                .setContentText(if (label.isEmpty()) "Waktunya!" else label)
                .setCategory(Notification.CATEGORY_ALARM)
                .setContentIntent(openIntent(ctx))
                .addAction(0, "Matikan", stopPi)
                .setTimeoutAfter(2 * 60 * 1000L)
                .setAutoCancel(true)
                .build()
            n.flags = n.flags or Notification.FLAG_INSISTENT
            nm.notify(900000 + (id % 100000), n)
        } catch (e: Exception) {
        }
    }

    fun stop(ctx: Context, id: Int) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(900000 + (id % 100000))
        } catch (e: Exception) {
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("id", -1)
        when (intent.action) {
            Alarms.ACTION_RING -> if (id >= 0) Alarms.ring(context, id)
            Alarms.ACTION_STOP -> Alarms.stop(context, id)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) Alarms.rescheduleAll(context)
    }
}
