package com.seemantgeolabs.xpsleep.core

import kotlinx.serialization.Serializable

private val addressFormat = Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")

@Serializable
data class BleSensor(val name: String, val address: String) {
    fun checked() {
        require(name.length <= 128 && address.matches(addressFormat)) { "Check the Bluetooth sensor name and address." }
    }
}

internal fun Preferences.checkBluetooth() {
    if (bleAddress.isEmpty()) require(bleName.length <= 128)
    else BleSensor(bleName, bleAddress).checked()
    oximeter?.checked()
    require(oximeter?.address != bleAddress) { "Choose a different device for oxygen." }
}

/** Timer-only and automatic sessions, and restores without consent, must forget both addresses. */
internal fun Preferences.withoutOptionalSensors() = copy(
    sonar = false, noise = false, clips = false, nudge = false, bleAddress = "", bleName = "", oximeter = null,
)

/** Each measurement comes from one service on one accessory, even during a connection loss. */
internal enum class BleRole {
    COMBINED, PULSE, OXYGEN;

    fun acceptsHeart() = this != OXYGEN
    fun acceptsOximeter(heartSubscribed: Boolean) = this != PULSE || !heartSubscribed

    fun reading(value: HeartReading, fromHeart: Boolean, heartSubscribed: Boolean): HeartReading? {
        if (fromHeart) return value.takeIf { acceptsHeart() }
        val bpm = value.bpm.takeIf { acceptsHeart() && !heartSubscribed }
        val oxygen = value.oxygen.takeUnless { this == PULSE }
        return if (bpm == null && oxygen == null) null else HeartReading(bpm, oxygen = oxygen)
    }
}

internal data class BleInput(val address: String, val role: BleRole)

internal fun Preferences.bleInputs(): List<BleInput> = buildList {
    if (!usesBluetooth) return@buildList
    if (bleAddress.isNotEmpty()) add(BleInput(bleAddress, if (oximeter == null) BleRole.COMBINED else BleRole.PULSE))
    if (oximeter != null) add(BleInput(oximeter.address, BleRole.OXYGEN))
}
