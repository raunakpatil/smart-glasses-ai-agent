package app.hermesglasses.wrist

import kotlin.math.sqrt

/**
 * Recognises a wrist shaken twice, from the gyroscope: four quick turns back and forth, of which three have to be clear.
 * Raising the wrist or turning a page is one turn, and slower.
 */
class Shakes {
    private var x = 0f; private var y = 0f; private var z = 0f
    private val turns = ArrayDeque<Long>()
    private var restUntil = 0L

    /** Ignores everything for a moment: opening Kish with a knock-knock is a wrist movement too. */
    fun rest(now: Long, ms: Long) { restUntil = now + ms; turns.clear() }

    /** Takes one reading, in radians a second. True when this completes a double shake. */
    fun turn(now: Long, x: Float, y: Float, z: Float): Boolean {
        val speed = sqrt(x * x + y * y + z * z)
        if (now < restUntil || speed < FAST) return false
        val back = turns.isEmpty() || x * this.x + y * this.y + z * this.z < 0
        while (turns.isNotEmpty() && now - turns.first() > WITHIN) turns.removeFirst()
        if (!back && turns.isNotEmpty()) return false // still the same turn
        this.x = x; this.y = y; this.z = z
        turns.addLast(now)
        if (turns.size < 3) return false
        rest(now, 1_500)
        return true
    }

    private companion object { const val FAST = 6f; const val WITHIN = 1_300L }
}
