package com.seemantgeolabs.xpsleep

import android.Manifest
import android.app.AppOpsManager
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.seemantgeolabs.xpsleep.platform.canReadScreenTimes
import com.seemantgeolabs.xpsleep.platform.screenGaps
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@SdkSuppress(minSdkVersion = 29)
@RunWith(AndroidJUnit4::class)
class MissedNightFlowTest : TrackingFixture() {
    @Test fun usageAccessIsAnExplicitAppOpAndTheAppRequestsNoSystemOnlyPermissions() {
        val pm = context.packageManager
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requested = requireNotNull(installed.requestedPermissions)
        val usage = Manifest.permission.PACKAGE_USAGE_STATS
        assertTrue(usage in requested)
        assertEquals(AppOpsManager.OPSTR_GET_USAGE_STATS, AppOpsManager.permissionToOp(usage))
        for (permission in requested.filter { it.startsWith("android.permission.") }) {
            val info = try {
                pm.getPermissionInfo(permission, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                continue // The manifest also declares permissions introduced in newer Android versions.
            }
            if (info.protection == PermissionInfo.PROTECTION_SIGNATURE) {
                assertTrue(permission, info.protectionFlags and PermissionInfo.PROTECTION_FLAG_APPOP != 0)
            }
        }
    }

    @Test fun missedNightUsesOnlyRequestedTimesAndLeavesTheJournalAlone() {
        shortcut("journal")
        waitFor("Add sleep")
        ui.onNodeWithText("Add sleep").performClick()
        ui.onNodeWithText("Open usage access").assertDoesNotExist()
        ui.onNodeWithText("Find screen-off times").assertDoesNotExist()
        tap("Forgot to track?")
        if (context.canReadScreenTimes()) {
            waitFor("Find screen-off times")
            ui.onNodeWithText("No complete intervals found", substring = true).assertDoesNotExist()
            tap("7 days")
            tap("Find screen-off times")
            ui.waitUntil(10_000) {
                ui.onAllNodes(hasText("No complete intervals found", substring = true) or
                    hasText("Tap a period", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            tap("3 days")
            ui.onNodeWithText("Tap a period", substring = true).assertDoesNotExist()
            ui.onNodeWithText("No complete intervals found", substring = true).assertDoesNotExist()
        } else {
            waitFor("Open usage access")
            ui.onNodeWithText("Find screen-off times").assertDoesNotExist()
            assertThrows(IllegalArgumentException::class.java) { context.screenGaps(1, emptyList()) }
        }
        for (days in listOf(0, 8)) assertThrows(IllegalArgumentException::class.java) { context.screenGaps(days, emptyList()) }
        back()
        waitFor("Add sleep")
        assertEquals(previous, store.open().history.map { it.id }.toSet())
        assertNull(store.checkpoint())
    }
}
