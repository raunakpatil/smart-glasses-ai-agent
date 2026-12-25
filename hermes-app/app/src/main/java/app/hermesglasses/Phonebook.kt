package app.hermesglasses

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.SmsManager

data class Person(val name: String, val number: String)

/** The phone's contacts, calls and texts. Nothing here runs until the user has said yes to the exact person and words. */
class Phonebook(private val context: Context) {
    private fun allowed(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    val canCall get() = allowed(Manifest.permission.CALL_PHONE) && allowed(Manifest.permission.READ_CONTACTS)
    val canText get() = allowed(Manifest.permission.SEND_SMS) && allowed(Manifest.permission.READ_CONTACTS)

    /** People matching a spoken name, best first, one entry each. */
    fun find(spoken: String): List<Person> {
        val all = mutableListOf<Person>()
        context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null,
            ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY + " DESC")?.use { c ->
            while (c.moveToNext()) all += Person(c.getString(0) ?: continue, c.getString(1) ?: continue)
        }
        return match(spoken, all)
    }

    @SuppressLint("MissingPermission") // checked by the caller with canCall
    fun call(number: String) {
        context.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), null)
    }

    fun text(number: String, words: String) {
        val sms = context.getSystemService(SmsManager::class.java)
        val parts = sms.divideMessage(words)
        if (parts.size > 1) sms.sendMultipartTextMessage(number, null, parts, null, null) else sms.sendTextMessage(number, null, words, null, null)
    }

    /** Leaves a page to finish on the phone: paying and confirming a booking stay with the user. */
    fun leaveLink(title: String, url: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(LINKS, "Things to finish on your phone", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(context, url.hashCode(), Intent(Intent.ACTION_VIEW, Uri.parse(url)), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(20_000 + (url.hashCode() and 0xFFF), Notification.Builder(context, LINKS).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title).setContentText(Uri.parse(url).host).setContentIntent(open).setAutoCancel(true)
            .setLocalOnly((context.applicationContext as GlassesApp).desk.linked.value).build())
    }

    companion object {
        private const val LINKS = "links"
        private val EMERGENCY = setOf("000", "112", "911", "999", "100", "101", "102", "108", "106")

        fun isEmergency(who: String) = who.filter { it.isDigit() } in EMERGENCY ||
            Regex("\\b(?:ambulance|police|fire brigade|fire department|emergency|triple zero|triple o)\\b").containsMatchIn(who.lowercase())

        fun match(spoken: String, all: List<Person>): List<Person> {
            fun plain(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N} ]"), "").trim()
            val want = plain(spoken).removePrefix("the ").removePrefix("my ")
            if (want.isEmpty()) return emptyList()
            fun score(p: Person): Int {
                val n = plain(p.name)
                return when {
                    n == want -> 3
                    n.split(" ").first() == want -> 2
                    want.split(" ").all { w -> n.split(" ").any { it == w } } -> 2
                    want.length >= 4 && n.contains(want) -> 1
                    else -> 0
                }
            }
            val scored = all.map { it to score(it) }.filter { it.second > 0 }
            val best = scored.maxOfOrNull { it.second } ?: return emptyList()
            return scored.filter { it.second == best }.map { it.first }.distinctBy { it.name }
        }
    }
}
