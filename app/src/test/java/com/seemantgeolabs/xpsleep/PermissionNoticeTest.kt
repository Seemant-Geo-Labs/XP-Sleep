package com.seemantgeolabs.xpsleep

import android.Manifest.permission.*
import org.junit.Assert.*
import org.junit.Test

class PermissionNoticeTest {
    @Test fun absentAndGrantedPermissionsNeverRaiseAnAlert() {
        assertNull(permissionNotice(emptyMap()))
        assertNull(permissionNotice(mapOf(POST_NOTIFICATIONS to true)))
        assertNull(permissionNotice(mapOf(RECORD_AUDIO to true, BLUETOOTH_CONNECT to true)))
    }

    @Test fun aDeniedSensorNamesTheFeatureAndNotificationWarningsHavePriority() {
        val microphone = mapOf(RECORD_AUDIO to false)
        val bluetooth = mapOf(BLUETOOTH_CONNECT to false)
        val both = microphone + bluetooth
        val alarm = mapOf(POST_NOTIFICATIONS to false)
        assertEquals("Microphone access is off. Sonar and sound analysis are unavailable.", permissionNotice(microphone))
        assertEquals("Nearby devices access is off. Bluetooth readings are unavailable.", permissionNotice(bluetooth))
        assertEquals("Microphone and Bluetooth access are off. Review Tracking setup.", permissionNotice(both))
        assertEquals("Notifications are off. Review Alarm check before bed.", permissionNotice(alarm))
        assertEquals(permissionNotice(alarm), permissionNotice(both + alarm))
        assertEquals(permissionNotice(bluetooth), permissionNotice(both + (RECORD_AUDIO to true)))
        assertEquals(permissionNotice(microphone), permissionNotice(both + (BLUETOOTH_CONNECT to true)))
    }
}
