package app.hermesglasses

import app.hermesglasses.wrist.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WristTest {
    @Test fun `what the phone sends arrives unchanged on the watch`() {
        val s = WristState(phase = "Talking", inCall = true, canTalk = true, busy = true, handsFree = true, mode = "Cooking", modes = listOf("Cooking", "Focus"),
            glasses = "82%", watching = "my bus", caption = "ನಮಸ್ಕಾರ \"guru\"", note = "Hi", timers = listOf(WristTimer(5, "10 minutes")),
            cards = listOf(WristCard("a", 1, "Text Ravi", "To Ravi", ask = WristAsk("p", WristAsk.Kind.Text, "Ravi", "Late, sorry!")),
                WristCard("b", 2, "", "Which one", alert = true, link = true, photo = true, ask = WristAsk("q", WristAsk.Kind.Choose, "", options = listOf("Ravi A", "Ravi B"))),
                WristCard("c", 3, "x", "y")), fresh = "a", loud = true, update = "2.4.31", updating = 40)
        assertEquals(s, WristState.fromJson(s.toJson()))
    }

    @Test fun `button presses arrive, nonsense is ignored`() {
        val d = WristDo(WristDo.Act.Pick, "p", "1", version = 1031)
        assertEquals(d, WristDo.fromJson(d.toJson()))
        assertNull(WristDo.fromJson("{\"act\":\"Explode\"}"))
        assertNull(WristDo.fromJson("hello"))
    }

    @Test fun `a release says what both apps should be`() {
        val r = Release.read("""{"code":1031,"name":"2.4.31","tag":"kish-1031","notes":"- One\n- Two\n","phone":{"sha256":"AB","size":5},"watch":{"sha256":"cd","size":3}}""")
        assertEquals(Release(1031, "2.4.31", "kish-1031", "- One\n- Two", AppFile("Kish.apk", "ab", 5), AppFile("Kish-Watch.apk", "cd", 3)), r)
    }

    @Test fun `a full screen of long answers fits in one message`() {
        val long = "ಕನ್ನಡ ".repeat(660).take(4_000)
        val sent = WristState(cards = List(8) { WristCard("$it", 1, long.take(300), long) }).toMessage()
        assertTrue(sent.size < 90_000)
        assertEquals("0", WristState.fromJson(String(sent)).cards.first().id) // the newest is kept
    }
}
