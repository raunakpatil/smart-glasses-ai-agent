package app.hermesglasses

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The app against the real Windows helper, on a Windows machine in CI. Skipped elsewhere. */
class LaptopTest {
    private val host = System.getenv("KISH_PC").orEmpty()
    private val code = System.getenv("KISH_PC_CODE").orEmpty()

    @Test fun pairsAndOpensAPage() = runBlocking {
        assumeTrue(host.isNotEmpty())
        val pc = Laptop(host, code.chunked(4).joinToString("-").lowercase())
        println("PC: " + pc.send(JSONObject().put("do", "hello")))
        val r = pc.send(JSONObject().put("do", "open").put("url", "https://example.com/a?q=ಕನ್ನಡ \" --incognito").put("screen", "other"))
        println("PC: $r")
        assertEquals("opened", r.getString("done"))
        assertTrue("the window wasn't found and placed", r.getBoolean("placed"))
        assertEquals("pressed", pc.send(JSONObject().put("do", "key").put("key", "Mute")).getString("done"))
        for (bad in listOf("file:///C:/Windows/notepad.exe", "http://example.com", "C:\\Windows\\notepad.exe")) {
            try { pc.send(JSONObject().put("do", "open").put("url", bad)); fail("opened $bad") } catch (e: LaptopError) { assertTrue(e.message!!.contains("Only web pages")) }
        }
    }

    @Test fun refusesTheWrongCode(): Unit = runBlocking {
        assumeTrue(host.isNotEmpty())
        try { Laptop(host, "WRONGCODEWRONGCO").send(JSONObject().put("do", "hello")); fail("accepted") } catch (e: LaptopError) { assertTrue(e.message!!.contains("code")) }
    }
}
