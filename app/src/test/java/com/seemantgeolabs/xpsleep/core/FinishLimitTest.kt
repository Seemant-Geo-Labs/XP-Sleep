package com.seemantgeolabs.xpsleep.core

import org.junit.Assert.*
import org.junit.Test

class FinishLimitTest {
    private val start = 1_798_345_600_000L
    private val limit = start + HOUR
    private val run = Running(start, Preferences(endRule = EndRule(60)), clock = Timebase(3, start - DAY))

    @Test fun recoveryChecksTheOriginalClockUntilThePhoneRestarts() {
        val clock = requireNotNull(run.clock)
        val elapsed = DAY + HOUR
        assertFalse(run.canResume(start - 1))
        assertTrue(run.canResume(start))
        assertTrue(run.canResume(limit - 1))
        assertFalse(run.canResume(limit))
        assertFalse(run.canResume(requireNotNull(clock.onBoot(3)).at(elapsed)))
        assertNull(clock.onBoot(4))
        assertNull(clock.onBoot(-1))
        assertNull(clock.copy(boot = -1).onBoot(-1))
        assertNull(run.copy(clock = null).clock.onBoot(3))
        assertSame(clock, clock.onBoot(3))
        val noLimit = run.copy(prefs = Preferences())
        assertTrue(noLimit.canResume(limit))
        assertFalse(noLimit.canResume(start + MAX_NIGHT))
    }

    @Test fun aPauseCannotRestartSensorsAtOrAfterTheEndOfTheSession() {
        val pause = requireNotNull(run.changePause(limit - MINUTE, 5, 0))
        assertNull(pause.changePause(limit, 0, 1))
        assertNull(pause.changePause(limit + 4 * MINUTE, 0, 1))
        assertNull(run.changePause(limit, 0, 0))
        assertNotNull(pause.changePause(limit - 1, 0, 1))
    }

    @Test fun aLongBreakSchedulesTheFinishBeforeTheRequestedResume() {
        val pause = requireNotNull(run.changePause(limit - MINUTE, 5, 0))
        assertEquals(limit + 4 * MINUTE, pause.resumeAt)
        assertEquals(limit, pause.pauseCheckAt)
        assertEquals(DAY + HOUR, pause.pauseCheckElapsed)
        assertTrue(pause.finishesDuringPause)
        assertEquals(limit, pause.pauseEnd(limit + MINUTE))
        assertEquals(limit - 1, pause.pauseEnd(limit - 1))
        assertFalse(pause.resumeDue(limit + 4 * MINUTE))
        val restored = json.decodeFromString<Running>(json.encodeToString(pause)).copy(clockShift = -HOUR)
        assertEquals(pause.pauseCheckElapsed, restored.pauseCheckElapsed)
        val resumed = requireNotNull(restored.changePause(limit - 1, 0, 1))
        assertNull(resumed.pauseCheckAt)
        assertFalse(resumed.finishesDuringPause)
        assertNull(resumed.pauseCheckElapsed)
    }

    @Test fun aBreakEndingAtTheLimitCannotLeaveAFictitiousResumeMarker() {
        val at = limit - 5 * MINUTE
        val pause = requireNotNull(run.changePause(at, 5, 0))
        val events = listOf(Event(at, EventType.PAUSE))
        val session = Analysis.finish(pause, limit, emptyList(), events)
        assertEquals(300, session.pausedSeconds())
        assertEquals(events, session.events)
    }

    @Test fun aBreakEndingJustBeforeTheLimitKeepsItsRealResumeTimeEvenAfterRecovery() {
        val at = limit - 5 * MINUTE - 1
        val pause = requireNotNull(run.changePause(at, 5, 0))
        assertFalse(pause.finishesDuringPause)
        assertEquals(limit - 1, pause.pauseCheckAt)
        assertEquals(DAY + HOUR - 1, pause.pauseCheckElapsed)
        assertTrue(pause.resumeDue(limit - 1))
        assertTrue(pause.resumeDue(limit + MINUTE))
        val result = Analysis.finish(pause, limit + MINUTE, emptyList(), listOf(Event(at, EventType.PAUSE)))
        assertEquals(limit, result.night.end)
        assertEquals(300, result.pausedSeconds())
        assertEquals(limit - 1, result.events.single { it.type == EventType.RESUME }.at)
    }

    @Test fun timersAndNapsKeepTheirOwnLimitsWhenAPauseRunsLong() {
        val timer = run.copy(prefs = run.prefs.copy(timerOnly = true))
        val at = limit - 2 * MINUTE
        val pause = requireNotNull(timer.changePause(at, 5, 0))
        val events = listOf(Event(at, EventType.PAUSE))
        val session = Analysis.finish(pause, limit + DAY, emptyList(), events)
        assertEquals(limit, session.night.end)
        assertTrue(session.night.pendingTimer)
        assertEquals(120, session.pausedSeconds())
        assertEquals(events, session.events)
        val nap = run.copy(napMin = 90)
        assertEquals(start + MAX_NIGHT, nap.finishLimit)
        val napPause = requireNotNull(nap.changePause(at, 5, 0))
        assertEquals(limit + 3 * MINUTE, napPause.pauseCheckAt)
        assertFalse(napPause.finishesDuringPause)
        val last = requireNotNull(nap.changePause(start + MAX_NIGHT - 1, 5, 0))
        assertTrue(last.finishesDuringPause)
        assertEquals(start + MAX_NIGHT, last.pauseCheckAt)
        assertNull(last.changePause(start + MAX_NIGHT, 0, 1))
    }

    @Test fun savingAtThePauseDeadlinePutsTheResumeBeforeStopAndDoesNotDuplicateItOnRetry() {
        val pause = requireNotNull(run.changePause(start, 5, 0))
        val end = requireNotNull(pause.resumeAt)
        val markers = listOf(Event(start, EventType.PAUSE), Event(end, EventType.STOP))
        val session = Analysis.finish(pause, end, emptyList(), markers)
        assertEquals(300, session.pausedSeconds())
        assertEquals(listOf(EventType.PAUSE, EventType.RESUME, EventType.STOP), session.events.map { it.type })
        assertEquals(session, Analysis.finish(pause, end, session.samples, session.events))
    }
}
