package app.hermesglasses.wrist

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.security.MessageDigest

/**
 * Lets Kish replace itself with a newer version, on the phone and on the watch. Android only accepts a file signed with the same
 * key as the installed app, so nobody else's file can take its place, wherever it came from.
 */
object SelfUpdate {
    /** What went wrong with the last installation, for the screens. */
    val problem = MutableStateFlow<String?>(null)

    fun allowed(context: Context) = context.packageManager.canRequestPackageInstalls()
    fun version(context: Context) = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { s -> val b = ByteArray(65_536); while (true) { val n = s.read(b); if (n < 0) break; digest.update(b, 0, n) } }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Hands the file to Android. The app is closed and replaced when it works; otherwise [problem] says why. */
    fun install(context: Context, apk: File) {
        problem.value = null
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED) // an app may update itself without asking each time
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("kish", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; session.fsync(out) }
            val result = Intent(context, InstallResult::class.java)
            // Android fills in the result, so this one has to be changeable. It can only reach this app's own receiver.
            session.commit(PendingIntent.getBroadcast(context, id, result, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
        }
    }
}

/** Android's answer to an installation. */
class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        Log.i("HermesGlasses", "install: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}")
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_PENDING_USER_ACTION -> { // Android wants the user to confirm this one
                val ask = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else null
                runCatching { context.startActivity(ask!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { SelfUpdate.problem.value = "Android wants you to confirm the update. Open Kish and try again." }
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> SelfUpdate.problem.value = "The update was cancelled."
            PackageInstaller.STATUS_FAILURE_BLOCKED -> SelfUpdate.problem.value = "The phone blocked the update. Samsung's Auto Blocker does that: turn it off in Settings, Security and privacy."
            PackageInstaller.STATUS_FAILURE_STORAGE -> SelfUpdate.problem.value = "There isn't enough free space for the update."
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                SelfUpdate.problem.value = "This version can't replace the one you have."
            else -> SelfUpdate.problem.value = "The update didn't install (${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.take(80) ?: "code $status"})."
        }
    }
}
