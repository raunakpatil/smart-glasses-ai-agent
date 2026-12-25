package app.hermesglasses.watch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.VibrationEffect
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import app.hermesglasses.wrist.WristAsk
import app.hermesglasses.wrist.WristCard
import app.hermesglasses.wrist.WristDo
import app.hermesglasses.wrist.WristState

/**
 * What reaches the wrist while Kish isn't on the screen. Things that wait for a decision and alerts buzz; an answer you are
 * already hearing in the glasses arrives silently.
 */
object Alerts {
    private const val LOUD = "loud"
    private const val SOFT = "soft"
    private const val CALL = "call"
    private const val CARD = 1
    private const val ONGOING = 2
    private const val UPDATE = 3

    fun update(context: Context, before: WristState?, now: WristState) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(LOUD, "Needs you", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) })
        nm.createNotificationChannel(NotificationChannel(SOFT, "Answers you're hearing", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CALL, "Talking to Kish", NotificationManager.IMPORTANCE_LOW))
        if (now.inCall != before?.inCall) if (now.inCall) nm.notify(ONGOING, ongoing(context)) else nm.cancel(ONGOING)
        if (Phone.onScreen && now.phase == "Hearing" && before?.phase != "Hearing") buzz(context, strong = true) // the microphone is open: speak now
        val card = now.cards.firstOrNull { it.id == now.fresh }
        when {
            card != null && Phone.onScreen -> buzz(context, strong = now.loud)
            card != null -> nm.notify(CARD, notification(context, card, now.loud))
            // What it asked has been dealt with elsewhere: a button that no longer does anything shouldn't stay.
            before?.cards?.firstOrNull()?.ask != null && now.cards.firstOrNull()?.ask == null -> nm.cancel(CARD)
        }
        if (now.update.isNotEmpty() && !Phone.onScreen && firstTime(context, "told", now.update)) nm.notify(UPDATE, NotificationCompat.Builder(context, LOUD)
            .setSmallIcon(R.drawable.ic_notification).setContentTitle("Kish ${now.update} is ready").setContentText("Tap to update your watch.").setAutoCancel(true).setLocalOnly(true)
            .setContentIntent(PendingIntent.getActivity(context, UPDATE, Intent(context, MainActivity::class.java).putExtra("update", true), PendingIntent.FLAG_IMMUTABLE)).build())
    }

    /** True once for every new [version], so nobody is told twice. */
    fun firstTime(context: Context, what: String, version: String): Boolean {
        val prefs = context.getSharedPreferences("watch", Context.MODE_PRIVATE)
        if (prefs.getString(what, "") == version) return false
        prefs.edit().putString(what, version).apply()
        return true
    }

    fun clear(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(CARD)

    fun buzz(context: Context, strong: Boolean) = context.getSystemService(VibratorManager::class.java).defaultVibrator
        .vibrate(VibrationEffect.createPredefined(if (strong) VibrationEffect.EFFECT_DOUBLE_CLICK else VibrationEffect.EFFECT_TICK))

    fun open(context: Context, card: String = ""): PendingIntent = PendingIntent.getActivity(context, card.hashCode(),
        Intent(context, MainActivity::class.java).putExtra("card", card), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notification(context: Context, card: WristCard, loud: Boolean): Notification {
        val ask = card.ask
        val b = NotificationCompat.Builder(context, if (loud) LOUD else SOFT).setSmallIcon(R.drawable.ic_notification).setAutoCancel(true)
            .setContentIntent(open(context, card.id)).setContentTitle(title(card)).setContentText(ask?.words?.ifEmpty { null } ?: card.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(ask?.words?.ifEmpty { null } ?: card.text)).setLocalOnly(true)
        if (ask != null && ask.kind != WristAsk.Kind.Choose) {
            b.addAction(button(context, verb(ask), WristDo.Act.Yes, ask.id))
            b.addAction(button(context, "Cancel", WristDo.Act.No, ask.id))
        }
        return b.build()
    }

    fun title(card: WristCard) = when (card.ask?.kind) {
        WristAsk.Kind.Text -> "Text ${card.ask.to}?"
        WristAsk.Kind.Call -> "Call ${card.ask.to}?"
        WristAsk.Kind.Choose -> "Which one?"
        null -> card.asked.ifBlank { "Kish" }
    }

    fun verb(ask: WristAsk) = if (ask.kind == WristAsk.Kind.Text) "Send" else "Call"

    private fun button(context: Context, label: String, act: WristDo.Act, id: String) = NotificationCompat.Action.Builder(0, label,
        PendingIntent.getBroadcast(context, (act.name + id).hashCode(), Intent(context, ButtonReceiver::class.java).putExtra("act", act.name).putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE)).build()

    /** Puts Kish's icon on the watch face during a call, as the way back. */
    private fun ongoing(context: Context): Notification {
        val b = NotificationCompat.Builder(context, CALL).setSmallIcon(R.drawable.ic_notification).setContentTitle("Talking to Kish")
            .setContentIntent(open(context)).setOngoing(true).setCategory(NotificationCompat.CATEGORY_CALL)
        OngoingActivity.Builder(context, ONGOING, b).setStaticIcon(R.drawable.ic_notification).setTouchIntent(open(context))
            .setStatus(Status.Builder().addTemplate("Talking to Kish").build()).build().apply(context)
        return b.build()
    }
}

/** Send, Call or Cancel, straight from the notification that shows exactly what it's about. */
class ButtonReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Phone.press(context, WristDo.Act.valueOf(intent.getStringExtra("act") ?: return), id = intent.getStringExtra("id").orEmpty())
        Alerts.clear(context)
        val done = goAsync()
        android.os.Handler(context.mainLooper).postDelayed({ done.finish() }, 5_000) // time for the message to leave
    }
}
