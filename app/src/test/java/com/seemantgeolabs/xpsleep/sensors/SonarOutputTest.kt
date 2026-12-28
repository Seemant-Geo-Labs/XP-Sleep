package com.seemantgeolabs.xpsleep.sensors

import android.media.AudioDeviceInfo.*
import org.junit.Assert.*
import org.junit.Test

class SonarOutputTest {
    @Test fun onlyInternalEndpointsMayCoexistWithTheProbeSpeaker() {
        for (type in listOf(TYPE_BUILTIN_SPEAKER, TYPE_BUILTIN_SPEAKER_SAFE, TYPE_BUILTIN_EARPIECE, TYPE_TELEPHONY)) {
            assertFalse("Internal endpoint $type", externalOutput(type))
        }
        val headphones = listOf(TYPE_WIRED_HEADSET, TYPE_WIRED_HEADPHONES, TYPE_USB_HEADSET, TYPE_HEARING_AID)
        val wireless = listOf(TYPE_BLUETOOTH_SCO, TYPE_BLUETOOTH_A2DP, TYPE_BLE_HEADSET, TYPE_BLE_SPEAKER, TYPE_BLE_BROADCAST)
        val wired = listOf(TYPE_USB_DEVICE, TYPE_USB_ACCESSORY, TYPE_AUX_LINE, TYPE_LINE_ANALOG, TYPE_LINE_DIGITAL,
            TYPE_DOCK, TYPE_DOCK_ANALOG, TYPE_HDMI, TYPE_HDMI_ARC, TYPE_HDMI_EARC)
        val other = listOf(TYPE_REMOTE_SUBMIX, TYPE_IP, TYPE_BUS, TYPE_MULTICHANNEL_GROUP, TYPE_UNKNOWN, Int.MAX_VALUE)
        for (type in headphones + wireless + wired + other) {
            assertTrue("Unsafe or unrecognized output $type", externalOutput(type))
        }
    }
}
