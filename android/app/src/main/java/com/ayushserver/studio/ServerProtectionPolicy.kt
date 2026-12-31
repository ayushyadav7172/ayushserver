package com.ayushserver.studio

/** Pure decision logic, independently unit tested. All safety actions are opt-in. */
internal object ServerProtectionPolicy {
    fun reason(now: Long, deadline: Long, enabled: Boolean, battery: Int?, charging: Boolean,
               temperatureTenths: Int?, minBattery: Int, maxTemp: Int): String? {
        if (deadline > 0 && now >= deadline) return "Auto-stop timer finished"
        if (!enabled) return null
        if (temperatureTenths != null && temperatureTenths >= maxTemp * 10) {
            return "Battery temperature limit reached"
        }
        if (!charging && battery != null && battery <= minBattery) return "Low battery limit reached"
        return null
    }
}
