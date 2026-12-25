package app.hermesglasses

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class LaptopError(message: String) : Exception(message)

/**
 * Talks to "Kish for PC" (pc-helper/kish-pc.ps1) on the same Wi-Fi. The PC sends a fresh random challenge each time and only
 * obeys a command signed with the pairing code, so nobody else on the network can open things, and an old command can't be replayed.
 */
class Laptop(private val host: String, code: String) {
    private val key = SecretKeySpec(clean(code).toByteArray(), "HmacSHA256")

    suspend fun send(command: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, PORT), 4_000)
                s.soTimeout = 20_000
                val input = s.getInputStream().bufferedReader()
                val challenge = input.readLine()?.removePrefix("KISH ") ?: throw LaptopError("The PC closed the connection.")
                val body = command.toString()
                s.getOutputStream().apply { write("${sign(challenge + body)} $body\n".toByteArray()); flush() }
                val line = input.readLine() ?: throw LaptopError("The PC didn't accept the code. Pair it again in Devices.")
                val answer = line.substringAfter(' ')
                if (line.substringBefore(' ') != sign("reply$challenge$answer")) throw LaptopError("That isn't your PC. Pair it again in Devices.")
                JSONObject(answer).also { a -> a.optString("error").takeIf { it.isNotEmpty() }?.let { throw LaptopError(it) } }
            }
        } catch (e: IOException) {
            throw LaptopError("I can't reach your PC. Check it's on, Kish for PC is running, and it's on the same Wi-Fi.")
        }
    }

    private fun sign(text: String): String =
        Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(text.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        const val PORT = 8795
        fun clean(code: String) = code.uppercase().filter { it.isLetterOrDigit() }
    }
}
