package app.hermesglasses

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** What the screen shows. Kept in memory only: what you say is never written to the phone. */
object Status {
    val inCall = MutableStateFlow(false)
    val lines = MutableStateFlow<List<String>>(emptyList())
    fun log(line: String) = lines.update { (it + line).takeLast(200) }
}

/** Keeps the call going with the screen off. */
class CallService : Service() {
    private var call: LiveCall? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            call?.hangUp() ?: stopSelf()
            return START_NOT_STICKY
        }
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        if (call == null) {
            Status.inCall.value = true
            call = LiveCall(this, HermesClient(SecureStore(this), Status::log), Status::log, onEnded = {
                Status.inCall.value = false
                stopSelf()
            }).also { it.start() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        call?.hangUp()
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Voice call", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CallService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Talking to Hermes").setContentText("The microphone is on").setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Hang up", stop).build()).build()
    }

    companion object {
        private const val CHANNEL = "call"
        private const val STOP = "app.hermesglasses.STOP"
        fun start(c: Context) { c.startForegroundService(Intent(c, CallService::class.java)) }
        fun stop(c: Context) { c.startService(Intent(c, CallService::class.java).setAction(STOP)) }
    }
}
