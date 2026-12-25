package app.hermesglasses

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings as AndroidSettings

/** Opens other apps for the user. Android only allows that from the background with "Appear on top" switched on. */
class PhoneActions(private val context: Context) {
    val allowed get() = AndroidSettings.canDrawOverlays(context)

    /** Null when it worked, else what to tell the user. */
    fun play(what: String): String? {
        if (!allowed) return NEEDS
        val music = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*").putExtra(SearchManager.QUERY, what)
        val youtube = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results").buildUpon().appendQueryParameter("search_query", what).build())
        return if (open(music) || open(youtube)) null else "Sorry, I couldn't find a music app on your phone."
    }

    /** A page from an earlier answer. False when Android doesn't let the app open it by itself. */
    fun page(url: String): Boolean = allowed && open(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    fun navigate(place: String): String? {
        if (!allowed) return NEEDS
        val go = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(place)))
        val map = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(place)))
        return if (open(go) || open(map)) null else "Sorry, I couldn't find a maps app on your phone."
    }

    private fun open(i: Intent) = runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

    private companion object {
        const val NEEDS = "I can't open other apps yet. In the app, go to Devices and allow music and directions."
    }
}

/** Turns a spoken TV command into the remote's keys. */
class TvActions(private val remote: TvRemote, private val settings: Settings) {
    suspend fun run(a: Skill.Tv): String {
        val host = remote.pairedHost ?: return "Your TV isn't connected yet. You can pair it in Devices."
        fun keys(code: Int, n: Int = 1) = List(n) { TvRemote.Op.Key(code) }
        val (ops, said) = when (a.action) {
            TvAction.VolumeUp -> keys(24, a.times) to "Turned the TV up."
            TvAction.VolumeDown -> keys(25, a.times) to "Turned the TV down."
            TvAction.Mute -> keys(164) to "Done."
            TvAction.On -> keys(224) to "Turning the TV on."
            TvAction.Off -> keys(223) to "Turning the TV off."
            TvAction.PlayPause -> keys(85) to "Done."
            TvAction.Home -> keys(3) to "Done."
            TvAction.Back -> keys(4) to "Done."
            TvAction.Play -> listOf(TvRemote.Op.Link(Jobs.video(a.what))) to "Playing ${a.what} on the TV."
            TvAction.OpenApp -> listOf(TvRemote.Op.Link("market://launch?id=" + Skills.TV_APPS.getValue(a.what))) to "Opening ${a.what} on the TV."
            TvAction.Hdmi -> keys(HDMI_1 + a.times - 1) to "Switched to HDMI ${a.times}."
            TvAction.Console -> settings.consolePort.value.let { port ->
                if (port == 0) return "Tell me which HDMI port your console uses, in Devices under TV."
                keys(224) + keys(HDMI_1 + port - 1) to "Switching to your console."
            }
        }
        return try {
            remote.run(host, ops)
            said
        } catch (e: Exception) {
            Diag.log("tv: ${e.message}")
            "I couldn't reach the TV. Check it's on and on the same Wi-Fi."
        }
    }

    private companion object { const val HDMI_1 = 243 }
}
