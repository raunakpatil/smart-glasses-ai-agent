package app.hermesglasses

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WireTest {
    @Test fun kannadaIsNeverCutInsideALetter() {
        val text = "ನಮಸ್ಕಾರ ಬೆಂಗಳೂರು 😀 ".repeat(40)
        val parts = Wire.chunks(text)
        assertEquals(text, parts.joinToString(""))
        assertTrue(parts.all { it.toByteArray().size <= 500 && !it.contains('\uFFFD') })
    }

    @Test fun answersGoToTheirQuestion() {
        val m = JSONObject(Wire.say(Wire.FRAMELESS, "d1", "hello", "e1").single())
        assertEquals("delegation.context.append", m.getString("type"))
        assertEquals("d1", m.getString("delegation_item_id"))
        assertEquals("speakable", m.getString("channel"))
    }

    @Test fun readsBothDialects() {
        val a = Wire.decode("""{"type":"delegation.created","item":{"type":"delegation","target":"client","id":"x"}}""")
        val b = Wire.decode("""{"type":"session.delegation.created","delegation":{"id":"x"}}""")
        assertEquals(Wire.Event.Delegation("x"), a)
        assertEquals(a, b)
        assertEquals(Wire.Event.Ignored, Wire.decode("not json"))
    }

    @Test fun addressIsAlwaysHttps() {
        assertEquals("https://a.example.com", HermesClient.normalise(" http://a.example.com/#/ "))
        assertEquals("", HermesClient.normalise("  "))
    }
}
