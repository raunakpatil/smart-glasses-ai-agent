package app.hermesglasses

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.SystemClock

/** Spoken timers. Android's own alarm service runs them, so they ring even if the app has been closed. */
object Timers {
    private const val PREFS = "timers"
    private const val CHANNEL = "timers"

    fun set(context: Context, seconds: Int) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = prefs.getInt("next", 1)
        val ids = prefs.getStringSet("ids", emptySet()).orEmpty()
        prefs.edit().putInt("next", id + 1).putStringSet("ids", ids + id.toString())
            .putLong("end$id", System.currentTimeMillis() + seconds * 1000L).putString("label$id", Skills.spoken(seconds)).apply()
        context.getSystemService(AlarmManager::class.java).setExactAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + seconds * 1000L, pending(context, id, Skills.spoken(seconds)))
    }

    /** The timers still running: when each ends, and what it's called. */
    fun running(context: Context): List<Pair<Long, String>> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getStringSet("ids", emptySet()).orEmpty().map { prefs.getLong("end$it", 0) to prefs.getString("label$it", "").orEmpty() }
            .filter { it.first > System.currentTimeMillis() }.sortedBy { it.first }
    }

    /** Returns how many were cancelled. */
    fun cancelAll(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ids = prefs.getStringSet("ids", emptySet()).orEmpty()
        ids.forEach { context.getSystemService(AlarmManager::class.java).cancel(pending(context, it.toInt(), "")) }
        prefs.edit().remove("ids").apply { ids.forEach { remove("end$it").remove("label$it") } }.apply()
        return ids.size
    }

    private fun pending(context: Context, id: Int, label: String) = PendingIntent.getBroadcast(context, id,
        Intent(context, TimerReceiver::class.java).putExtra("id", id).putExtra("label", label),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun ring(context: Context, id: Int, label: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putStringSet("ids", prefs.getStringSet("ids", emptySet()).orEmpty() - id.toString()).remove("end$id").remove("label$id").apply()
        (context.applicationContext as GlassesApp).desk.alert("Time's up", "Your $label timer has finished.")
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Timers", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            enableVibration(true)
        })
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(10_000 + id, Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Time's up").setContentText("Your $label timer has finished").setContentIntent(open).setAutoCancel(true)
            .setCategory(Notification.CATEGORY_ALARM).setLocalOnly((context.applicationContext as GlassesApp).desk.linked.value).build().apply { flags = flags or Notification.FLAG_INSISTENT })
    }
}

class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) =
        Timers.ring(context, intent.getIntExtra("id", 0), intent.getStringExtra("label").orEmpty())
}
