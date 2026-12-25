package app.hermesglasses

import android.app.Activity
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Test builds only: a plain connection to a simulated watch, which Google's own link can't be paired with. See tools/e2e/watch.sh. */
class TestWatchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val desk = (application as GlassesApp).desk
        if (desk.line !is Line) {
            val line = Line { path, body -> CoroutineScope(Dispatchers.Default).launch { desk.receive(path, body) } }
            desk.line = line
            CoroutineScope(Dispatchers.Default).launch { desk.find() }
        }
        intent.getStringExtra("hear")?.let { HeldMic.testAudio = java.io.File(filesDir, it).inputStream(); Diag.log("test sound: $it") }
        finish()
    }

    private class Line(received: (String, ByteArray) -> Unit) : WatchLine {
        @Volatile private var socket: Socket? = null

        init {
            thread(isDaemon = true) {
                val server = ServerSocket(8796)
                while (true) {
                    val s = server.accept()
                    socket = s
                    thread(isDaemon = true) {
                        runCatching {
                            val from = DataInputStream(s.getInputStream())
                            while (true) { val path = from.readUTF(); received(path, ByteArray(from.readInt()).also(from::readFully)) }
                        }
                    }
                }
            }
        }

        override suspend fun reachable() = true
        override suspend fun send(path: String, body: ByteArray): Boolean = withContext(Dispatchers.IO) {
            val s = socket ?: return@withContext false
            runCatching { synchronized(s) { DataOutputStream(s.getOutputStream()).apply { writeUTF(path); writeInt(body.size); write(body); flush() } } }.isSuccess
        }
    }
}
