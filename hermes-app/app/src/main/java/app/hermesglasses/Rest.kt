package app.hermesglasses

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Why Kish isn't listening although hands-free is on. */
enum class Rest(val label: String) {
    NoGlasses("Resting until your glasses connect"),
    Hot("Resting while your phone cools down"),
    LowBattery("Resting: your phone's battery is under 15%"),
}

/** Watches the phone's heat and battery. Costs nothing between changes: Android calls when there is one. */
class Energy(context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)
    private var heat = power.currentThermalStatus
    private var level = 100
    private var charging = false
    private val _rest = MutableStateFlow<Rest?>(null)
    /** Heat or battery reason to stop listening, or null. */
    val rest: StateFlow<Rest?> = _rest
    private val _calm = MutableStateFlow(false)
    /** Whether decorative motion should stand still: the phone is warm, or in its own battery saver. */
    val calm: StateFlow<Boolean> = _calm

    init {
        power.addThermalStatusListener { heat = it; update() }
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.action == Intent.ACTION_BATTERY_CHANGED) {
                    level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                    charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                }
                update()
            }
        }, IntentFilter(Intent.ACTION_BATTERY_CHANGED).apply { addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) }, Context.RECEIVER_NOT_EXPORTED)
        update()
    }

    @Synchronized private fun update() {
        _rest.value = decide(_rest.value, heat, level, charging)
        _calm.value = heat >= PowerManager.THERMAL_STATUS_MODERATE || power.isPowerSaveMode
    }

    companion object {
        /** Starts resting at "severe" heat or under 15%, and only stops once clearly better, so it doesn't flip back and forth. */
        fun decide(now: Rest?, heat: Int, level: Int, charging: Boolean): Rest? = when {
            heat >= PowerManager.THERMAL_STATUS_SEVERE -> Rest.Hot
            now == Rest.Hot && heat >= PowerManager.THERMAL_STATUS_MODERATE -> Rest.Hot
            !charging && level < if (now == Rest.LowBattery) 20 else 15 -> Rest.LowBattery
            else -> null
        }
    }
}
