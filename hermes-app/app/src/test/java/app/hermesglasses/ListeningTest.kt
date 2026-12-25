package app.hermesglasses

import app.hermesglasses.wrist.Shakes
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class ListeningTest {
    private fun tone(n: Int, loud: Int = 8_000, size: Int = 160) = ShortArray(size) { (sin(it * 0.3 + n) * loud).toInt().toShort() }
    private fun HeldMic.line(frame: ShortArray, rate: Int = 16_000): ShortArray {
        val b = ByteBuffer.allocateDirect(frame.size * 2).order(ByteOrder.nativeOrder())
        b.asShortBuffer().put(frame)
        pass(b, frame.size * 2, rate)
        return ShortArray(frame.size).also { b.asShortBuffer().get(it) }
    }

    @Test fun `button mode sends nothing until the button is held, and nothing after`() {
        val mic = HeldMic {}.apply { conversation = false }
        assertTrue(mic.line(tone(1)).all { it == 0.toShort() })
        mic.hold(auto = false)
        assertArrayEquals(tone(2), mic.line(tone(2)))
        mic.release()
        assertTrue(mic.line(tone(3)).all { it == 0.toShort() })
        assertTrue(mic.drained)
    }

    @Test fun `words said before the line was open arrive first and in order`() {
        val mic = HeldMic {}.apply { conversation = false; hold(auto = false) }
        repeat(3) { mic.early(tone(it), 16_000) }
        assertArrayEquals(tone(0), mic.line(tone(3)))
        mic.release()
        assertFalse(mic.drained)
        assertArrayEquals(tone(1), mic.line(tone(9)))
        assertArrayEquals(tone(2), mic.line(tone(9)))
        assertArrayEquals(tone(3), mic.line(tone(9)))
        assertTrue(mic.line(tone(9)).all { it == 0.toShort() })
    }

    @Test fun `a conversation is passed on untouched`() {
        val mic = HeldMic {}
        assertArrayEquals(tone(4), mic.line(tone(4)))
        mic.hold(auto = false)
        assertArrayEquals(tone(5), mic.line(tone(5)))
        assertTrue(mic.drained)
    }

    @Test fun `stops by itself when it goes quiet, not during a short pause`() {
        var over = 0
        val mic = HeldMic { over++ }.apply { conversation = false; hold(auto = true) }
        fun say(seconds: Double, loud: Int) = repeat((seconds * 100).toInt()) { mic.line(tone(it, loud)) }
        say(0.5, 10); say(2.0, 6_000); say(1.0, 10); say(1.0, 6_000)
        assertEquals(0, over)
        say(2.5, 10)
        assertTrue(over > 0)
    }

    @Test fun `gives up when nothing is said`() {
        var over = 0
        val mic = HeldMic { over++ }.apply { conversation = false; hold(auto = true) }
        repeat(700) { mic.line(tone(it, 10)) }
        assertEquals(0, over)
        repeat(200) { mic.line(tone(it, 10)) }
        assertTrue(over > 0)
    }

    private fun shaken(turns: Double, perSecond: Double, speed: Double): Boolean {
        val s = Shakes()
        return (0..(turns / perSecond * 50).toInt()).any { i -> s.turn(i * 20L, (sin(2 * PI * perSecond * i / 50) * speed).toFloat(), 0.5f, 0f) }
    }

    @Test fun `two quick shakes count, ordinary movement doesn't`() {
        assertTrue(shaken(2.0, 2.5, 10.0))
        assertTrue(shaken(2.0, 3.5, 14.0))
        assertFalse(shaken(0.5, 1.0, 9.0)) // raising the wrist
        assertFalse(shaken(1.0, 1.5, 9.0)) // one turn there and back
        assertFalse(shaken(6.0, 1.0, 4.0)) // walking
    }

    @Test fun `the movement that opened Kish doesn't count as a shake`() {
        val s = Shakes().apply { rest(0, 2_000) }
        assertFalse((0..90).any { i -> s.turn(i * 20L, (sin(i * 0.4) * 12).toFloat(), 0f, 0f) })
    }
}
