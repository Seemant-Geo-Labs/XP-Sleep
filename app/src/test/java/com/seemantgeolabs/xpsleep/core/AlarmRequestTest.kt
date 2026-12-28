package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar

class AlarmRequestTest {
    @Test fun androidWeekStartsOnSundayAndDuplicateDaysStillSetOneBit() {
        val prefs = Preferences()
        val all = (Calendar.SUNDAY..Calendar.SATURDAY).toList()
        assertEquals(127, AlarmRequest.from(0, 0, "", all).draft(prefs).checked().days)
        for ((index, day) in all.withIndex()) {
            val expected = listOf(64, 1, 2, 4, 8, 16, 32)[index]
            assertEquals(expected, AlarmRequest.from(23, 59, "", listOf(day, day)).days)
        }
        assertEquals(96, AlarmRequest.from(1, 0, "", listOf(7, 1)).days)
        assertEquals(31, AlarmRequest.from(9, 0, "", listOf(2, 3, 4, 5, 6)).days)
    }

    @Test fun externalProposalInheritsLocalSoundAndTasksButCannotWakeEarlyOrStartTracking() {
        val defaults = Alarm(title = "Not public", days = 127, tone = Tone.BIRDS, challenge = Challenge.MATH,
            options = WakeOptions(smartStart = true), smartMin = 60)
        val prefs = Preferences(alarmDefaults = defaults, bedtime = 1290, goalMin = 450)
        val request = AlarmRequest.from(23, 59, "  Tomorrow\n\u202eearly\u2066  ", emptyList())
        assertEquals(1439, request.minute)
        assertNull(AlarmRequest.from(null, null, "", emptyList()).minute)
        assertEquals(request, json.decodeFromString<AlarmRequest>(json.encodeToString(request)))
        val draft = request.draft(prefs).checked()
        assertEquals("Tomorrow early", draft.title)
        assertEquals(1439, draft.minute)
        assertEquals(0, draft.days)
        assertEquals(0, draft.smartMin)
        assertFalse(draft.options.smartStart)
        assertEquals(Tone.BIRDS, draft.tone)
        assertEquals(Challenge.MATH, draft.challenge)
        assertNotEquals(defaults.id, draft.id)
        assertNotEquals(draft.id, request.draft(prefs).id)
        assertEquals(0, AlarmRequest.from(0, null, "", emptyList()).minute)
        assertEquals(300, AlarmRequest.from(null, null, "", emptyList()).draft(prefs).minute)
    }

    @Test fun malformedClockFieldsAndDaysNeverBecomeDifferentAlarms() {
        for (hour in listOf(-1, 24)) invalid { AlarmRequest.from(hour, 0, "", emptyList()) }
        for (minute in listOf(-1, 60)) invalid { AlarmRequest.from(12, minute, "", emptyList()) }
        invalid { AlarmRequest.from(null, 0, "", emptyList()) }
        for (day in listOf(0, 8)) invalid { AlarmRequest.from(12, 0, "", listOf(day)) }
        invalid { AlarmRequest.from(12, 0, "", List(8) { 1 }) }
        val edge = "x".repeat(79)
        assertEquals(edge, AlarmRequest.from(6, 30, "$edge🌙", emptyList()).title)
    }
}
