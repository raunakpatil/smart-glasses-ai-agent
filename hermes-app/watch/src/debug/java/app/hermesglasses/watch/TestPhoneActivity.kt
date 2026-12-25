package app.hermesglasses.watch

import android.app.Activity
import android.os.Bundle
import app.hermesglasses.wrist.WristDo
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Test builds only: connects to a simulated phone, and types a question for the tests. See tools/e2e/watch.sh. */
class TestPhoneActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext
        if (Phone.testLine == null) thread(isDaemon = true) {
            while (true) {
                runCatching {
                    val s = Socket("10.0.2.2", 8796)
                    val to = DataOutputStream(s.getOutputStream())
                    Phone.testLine = { path, body ->
                        withContext(Dispatchers.IO) { runCatching { synchronized(to) { to.writeUTF(path); to.writeInt(body.size); to.write(body); to.flush() } }.isSuccess }
                    }
                    val from = DataInputStream(s.getInputStream())
                    while (true) { val path = from.readUTF(); Phone.receive(app, path, ByteArray(from.readInt()).also(from::readFully)) }
                }
                Thread.sleep(1_000)
            }
        }
        intent.getStringExtra("ask")?.let { Phone.press(app, WristDo.Act.Ask, text = it) }
        finish()
    }
}
