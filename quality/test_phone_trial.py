"""Check the phone trial summary using synthetic XP-Sleep timelines."""
import csv
import io
import runpy
import sys
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

import phone_trial

HEADER = ["xp_timeline_version", "kind", "source", "offset_ms", "duration_ms", "local_start", "activity",
          "original_activity", "awake_cause", "sparse_signals", "motion", "sonar", "noise_dbfs", "light_lux",
          "heart_bpm", "hrv_rmssd_ms", "oxygen_percent", "breaths_per_minute", "snore_seconds", "imported_motion",
          "imported_noise", "imported_stage", "event_type", "confidence_percent", "snooze_minutes", "battery_percent",
          "charging"]


def data(*rows: dict[str, str]) -> io.StringIO:
    stream = io.StringIO()
    writer = csv.DictWriter(stream, HEADER)
    writer.writeheader()
    for row in rows:
        writer.writerow({"xp_timeline_version": "1", "source": "TRACKED", "kind": "INTERVAL", "offset_ms": "0",
                         "duration_ms": "30000", "activity": "QUIET", **row})
    stream.seek(0)
    return stream


def event(name: str, at: int) -> dict[str, str]:
    return {"kind": "EVENT", "event_type": name, "offset_ms": str(at), "duration_ms": "0", "activity": ""}


def nap(at: int = 300_012) -> io.StringIO:
    return data(event("START", 0), {"duration_ms": "302617", "local_start": "2026-11-01T01:59:12-04:00"},
                event("NOTE", 317), event("ALARM", at), event("DISMISS", 302_000), event("STOP", 302_617))


def snoozed(minutes: str = "1", *, start: int = 0, stop: int = 490_000) -> io.StringIO:
    return data({"duration_ms": "490000"}, event("START", start), event("ALARM", 300_213),
                event("SNOOZE", 307_810) | {"snooze_minutes": minutes}, event("CLOCK", 307_820),
                event("ALARM", 367_785), event("DISMISS", 380_001), event("STOP", stop))


class TimelineTest(TestCase):
    def test_partial_signals_zeroes_pauses_and_unknown_time_remain_distinct(self) -> None:
        trial = phone_trial.review(data(
            {"motion": "0", "heart_bpm": "78", "light_lux": "0", "sparse_signals": "HEART|MOVE",
             "noise_dbfs": "-67", "snore_seconds": "0", "original_activity": "AWAKE"},
            {"offset_ms": "30000", "activity": "UNKNOWN", "motion": "3", "sonar": "0", "sparse_signals": "SONAR"},
            {"kind": "GAP", "activity": "", "offset_ms": "60000", "duration_ms": "5001"},
            {"offset_ms": "65001", "activity": "PAUSED"},
            {"kind": "GAP", "activity": "", "offset_ms": "95001", "duration_ms": "305"},
        ))
        self.assertEqual(95_306, trial.elapsed)
        self.assertEqual({"QUIET": 30_000, "PAUSED": 30_000, "GAP": 5306, "UNKNOWN": 30_000}, trial.duration)
        self.assertEqual(5001, trial.longest_gap)
        self.assertEqual(3, trial.intervals)
        self.assertEqual({"motion": 2, "heart_bpm": 1, "light_lux": 1, "sonar": 1,
                          "noise_dbfs": 1, "snore_seconds": 1}, trial.readings)
        self.assertEqual({"motion": 1, "heart_bpm": 1, "sonar": 1}, trial.sparse)
        self.assertIn("motion: 2 (1 marked partial)", trial.summary())
        self.assertIn("oxygen_percent: 0", trial.summary())
        self.assertRaisesRegex(ValueError, "Include event", trial.alarm_delay, 5)

    def test_each_sensor_has_its_own_missing_intervals_and_a_pause_breaks_the_run(self) -> None:
        trial = phone_trial.review(data(
            {"motion": "0", "heart_bpm": "64", "oxygen_percent": "96"},
            {"offset_ms": "30000", "motion": "1", "oxygen_percent": "95"},
            event("NOTE", 45_000),
            {"kind": "GAP", "activity": "", "offset_ms": "60000", "duration_ms": "4001"},
            {"offset_ms": "64001", "motion": "2", "activity": "UNKNOWN", "sparse_signals": "MOVE"},
            {"offset_ms": "94001", "activity": "PAUSED", "duration_ms": "300000"},
            {"offset_ms": "394001", "motion": "0", "duration_ms": "50000"},
            {"offset_ms": "444001", "heart_bpm": "65", "sparse_signals": "HEART", "duration_ms": "12000"},
            {"offset_ms": "456001", "motion": "0", "oxygen_percent": "96", "duration_ms": "30000"},
            {"kind": "GAP", "activity": "", "offset_ms": "486001", "duration_ms": "310"},
        ))
        self.assertEqual(64_001, trial.longest_blank["heart_bpm"])
        self.assertEqual(62_000, trial.longest_blank["oxygen_percent"])
        self.assertEqual(12_000, trial.longest_blank["motion"])
        self.assertEqual(94_001, trial.longest_blank["sonar"])
        self.assertIn("heart_bpm: 2 (1 marked partial); longest blank: 64001 ms", trial.summary())
        self.assertIn("sonar: 0 (0 marked partial); no readings", trial.summary())
        self.assertNotIn("94001 ms", trial.summary())

    def test_usable_activity_time_excludes_partial_signals_and_counts_mixed_intervals_once(self) -> None:
        trial = phone_trial.review(data(
            {"motion": "0", "sonar": "0", "heart_bpm": "65"},
            {"offset_ms": "30000", "heart_bpm": "67", "motion": "0", "sparse_signals": "MOVE", "activity": "AWAKE"},
            {"offset_ms": "60000", "heart_bpm": "66", "oxygen_percent": "97", "sparse_signals": "HEART"},
            {"offset_ms": "90000", "duration_ms": "200", "kind": "GAP", "activity": ""},
            {"offset_ms": "90200", "noise_dbfs": "-55", "light_lux": "10"},
            {"offset_ms": "120200", "activity": "PAUSED"},
            {"offset_ms": "150200", "motion": "4", "sonar": "0", "sparse_signals": "MOVE|SONAR"},
            {"offset_ms": "180200", "duration_ms": "1234", "sonar": "0", "heart_bpm": "68"},
            {"offset_ms": "181434", "duration_ms": "765", "heart_bpm": "70", "original_activity": "AWAKE"},
        ))
        self.assertEqual(61_999, trial.activity_ms)
        self.assertEqual(30_765, trial.pulse_alone_ms)
        self.assertEqual(60_200, trial.longest_without_activity)
        self.assertIn("Usable activity signal: 61999 of 152199 ms", trial.summary())
        self.assertIn("Pulse alone: 30765 ms; longest stretch without a usable signal: 60200 ms", trial.summary())
        self.assertIn("Usable activity signal: 0 of 0 ms", phone_trial.review(data({"activity": "PAUSED"})).summary())

    def test_a_reported_zero_is_a_reading_and_a_partial_last_second_is_preserved(self) -> None:
        trial = phone_trial.review(data(
            {"noise_dbfs": "0", "snore_seconds": "0", "motion": "0"},
            {"offset_ms": "30000", "motion": "0", "duration_ms": "125"},
        ))
        self.assertEqual(0, trial.longest_blank["motion"])
        self.assertEqual(125, trial.longest_blank["noise_dbfs"])
        self.assertEqual(125, trial.longest_blank["snore_seconds"])
        self.assertIn("motion: 2 (0 marked partial); longest blank: 0 ms", trial.summary())

    def test_clock_labels_do_not_affect_the_elapsed_alarm_time(self) -> None:
        for offset in (-1, 0, 1500):
            trial = phone_trial.review(nap(300_000 + offset))
            self.assertEqual(offset, trial.alarm_delay(5))
            self.assertEqual(302_617, trial.elapsed)
            self.assertNotIn("2026", trial.summary())
        for minutes in (0, -1, 2881):
            self.assertRaisesRegex(ValueError, "2880", trial.alarm_delay, minutes)

    def test_ambiguous_or_edited_alarms_cannot_check_a_countdown(self) -> None:
        for name in ("ALARM", "TIMEOUT", "SNOOZE", "DISMISS"):
            trial = phone_trial.review(data({}, event("START", 0), event("ALARM", 15_000), event(name, 16_000),
                                            event("DISMISS", 17_000), event("STOP", 30_000)))
            self.assertRaisesRegex(ValueError, "one alarm", trial.alarm_delay, 5)
        for start, stop in [(1, 30_000), (0, 29_999)]:
            trial = phone_trial.review(data({}, event("START", start), event("ALARM", 1200),
                                            event("DISMISS", 2000), event("STOP", stop)))
            self.assertRaisesRegex(ValueError, "untrimmed", trial.alarm_delay, 5)

    def test_one_snooze_uses_the_action_time_and_the_recorded_number_of_minutes(self) -> None:
        trial = phone_trial.review(snoozed())
        self.assertEqual((213, -25), trial.snooze_delays(5, 1))
        self.assertRaisesRegex(ValueError, "one alarm", trial.alarm_delay, 5)
        self.assertRaisesRegex(ValueError, "2880", trial.snooze_delays, 0, 1)
        for minutes in (0, 61):
            self.assertRaisesRegex(ValueError, "1 to 60", trial.snooze_delays, 5, minutes)
        for recorded, expected in [("", 1), ("2", 1), ("1", 2)]:
            review = phone_trial.review(snoozed(recorded))
            self.assertRaisesRegex(ValueError, "snooze duration", review.snooze_delays, 5, expected)
        for changed in (snoozed(start=1), snoozed(stop=489_999)):
            self.assertRaisesRegex(ValueError, "untrimmed", phone_trial.review(changed).snooze_delays, 5, 1)

    def test_snooze_check_requires_two_rings_one_snooze_and_a_final_dismissal(self) -> None:
        for middle in [(), ("SNOOZE",), ("SNOOZE", "TIMEOUT"), ("SNOOZE", "ALARM", "ALARM"),
                       ("SNOOZE", "ALARM", "SNOOZE", "ALARM"), ("ALARM", "SNOOZE"), ("DISMISS", "ALARM")]:
            actions = [event(name, 2000 + i) for i, name in enumerate(middle)]
            trial = phone_trial.review(data({}, event("START", 0), event("ALARM", 1000), *actions,
                                            event("DISMISS", 10_000), event("STOP", 30_000)))
            self.assertRaisesRegex(ValueError, "one snooze", trial.snooze_delays, 5, 1)

    def test_malformed_columns_mixed_records_and_missing_intervals_fail(self) -> None:
        header = ",".join(HEADER)
        for lines in ([], ["note,id"], [header + ",kind"], [header + ",note"], [header, "1,TRACKED"], [header]):
            self.assertRaises(ValueError, phone_trial.review, lines)
        for row in ({"xp_timeline_version": "2"}, {"source": "TIMER"}, {"kind": "IMPORTED_STAGE"},
                    {"activity": "MISSING"}, {"kind": "GAP"}, {"offset_ms": "1"}, {"duration_ms": "0"},
                    {"duration_ms": "-1"}, {"duration_ms": "NaN"}, {"event_type": "ALARM"}):
            self.assertRaises(ValueError, phone_trial.review, data(row))
        self.assertRaisesRegex(ValueError, "saved intervals", phone_trial.review, data(event("STOP", 1000)))
        with patch.object(phone_trial, "MAX_ROWS", 1):
            self.assertRaisesRegex(ValueError, "rows", phone_trial.review, data({}, event("STOP", 30_000)))

    def test_intervals_and_events_have_separate_size_limits(self) -> None:
        day = {"duration_ms": "86400000"}
        self.assertEqual(172_800_000, phone_trial.review(data(day, day | {"offset_ms": "86400000"})).elapsed)
        self.assertRaisesRegex(ValueError, "one day", phone_trial.review, data({"duration_ms": "86400001"}))
        with patch.object(phone_trial, "MAX_INTERVALS", 1), patch.object(phone_trial, "MAX_EVENTS", 1):
            self.assertEqual(1, phone_trial.review(data({}, event("NOTE", 200))).intervals)
            self.assertRaisesRegex(ValueError, "Too many", phone_trial.review, data({}, {"offset_ms": "30000"}))
            self.assertRaisesRegex(ValueError, "event", phone_trial.review, data({}, event("NOTE", 0), event("STOP", 30_000)))

    def test_corrections_keep_the_original_awake_cause(self) -> None:
        corrected = {"original_activity": "AWAKE", "awake_cause": "PULSE", "heart_bpm": "77"}
        trial = phone_trial.review(data(corrected, {"offset_ms": "30000", "activity": "AWAKE", "awake_cause": "UNLOCK"}))
        self.assertEqual(30_000, trial.pulse_alone_ms)
        for row in ({"original_activity": "UNKNOWN"}, {"original_activity": "PAUSED"}, {"original_activity": "WAKE"},
                    {"activity": "MOVING", "original_activity": "QUIET"}, {"awake_cause": "PULSE"},
                    corrected | {"awake_cause": "NOISE"}, {"imported_stage": "REM"}, {"imported_noise": "0"},
                    {"imported_motion": "0"}, event("NOTE", 0) | corrected):
            self.assertRaises(ValueError, phone_trial.review, data(row))

    def test_event_details_cannot_disguise_an_extra_alarm_or_snooze(self) -> None:
        for field in ("confidence_percent", "battery_percent", "charging", "snooze_minutes"):
            self.assertRaisesRegex(ValueError, "event details", phone_trial.review, data({field: "1"}))
        for row in (event("ALARM ", 50), event("NOTE", 50) | {"snooze_minutes": "1"},
                    event("SNOOZE", 50) | {"snooze_minutes": "0"}, event("SNOOZE", 50) | {"snooze_minutes": "61"},
                    event("START", 50) | {"charging": "yes"}, event("START", 50) | {"battery_percent": "101"},
                    event("COUGH", 50) | {"confidence_percent": "-1"}):
            self.assertRaises(ValueError, phone_trial.review, data({}, row))
        trial = phone_trial.review(data(event("START", 0) | {"charging": "false", "battery_percent": "0"}, {},
                                         event("COUGH", 20) | {"confidence_percent": "100"},
                                         event("ALARM", 1000), event("SNOOZE", 1200) | {"snooze_minutes": "60"},
                                         event("STOP", 30_000) | {"charging": "true", "battery_percent": "100"}))
        self.assertEqual([("START", 0), ("ALARM", 1000), ("SNOOZE", 1200), ("STOP", 30_000)], trial.markers)
        self.assertRaisesRegex(ValueError, "one alarm", trial.alarm_delay, 5)

    def test_out_of_order_rows_overlaps_and_unmarked_holes_fail(self) -> None:
        for at in ("29999", "30001", "1234567890"):
            self.assertRaises(ValueError, phone_trial.review, data({}, {"offset_ms": at}))
        self.assertRaises(ValueError, phone_trial.review, data({}, event("NOTE", 2), event("NOTE", 1)))
        self.assertRaisesRegex(ValueError, "event times", phone_trial.review, data({}, event("STOP", 30_001)))
        with patch.object(phone_trial, "MAX_MS", 60_000):
            self.assertEqual(60_000, phone_trial.review(data({}, {"offset_ms": "30000"})).elapsed)
            self.assertRaises(ValueError, phone_trial.review, data({}, {"offset_ms": "30000", "duration_ms": "30001"}))

    def test_only_intervals_can_have_readings(self) -> None:
        for row in ({"motion": "101"}, {"sparse_signals": "SONAR"}, {"sparse_signals": "LIGHT", "light_lux": "1"},
                    {"activity": "PAUSED", "motion": "0"}, {"activity": "PAUSED", "sparse_signals": "MOVE"},
                    {"sparse_signals": "MOVE|MOVE", "motion": "1"}, {"snore_seconds": "0"},
                    {"noise_dbfs": "-90", "snore_seconds": "31"}, {"kind": "GAP", "activity": "", "heart_bpm": "60"}):
            self.assertRaises(ValueError, phone_trial.review, data(row, {"offset_ms": "30000"}))
        for row in (event("NOTE", 0) | {"sonar": "0"}, event("NOTE", 0) | {"duration_ms": "1"},
                    event("", 0), event("NOTE", 0) | {"activity": "AWAKE"}):
            self.assertRaises(ValueError, phone_trial.review, data(row, {}))
        trial = phone_trial.review(data({"noise_dbfs": "-160", "snore_seconds": "1", "duration_ms": "1"}))
        self.assertEqual(1, trial.readings["snore_seconds"])


class TrialCommandTest(TestCase):
    def setUp(self) -> None:
        self.path = Path(self.enterContext(TemporaryDirectory())) / "trial.csv"
        self.output = self.enterContext(redirect_stdout(io.StringIO()))
        self.errors = self.enterContext(redirect_stderr(io.StringIO()))

    def test_works_with_and_without_alarm_comparison(self) -> None:
        self.path.write_text(nap().getvalue(), encoding="utf-8-sig", newline="")
        args = ["phone_trial.py", str(self.path)]
        with patch.object(sys, "argv", args):
            phone_trial.main()
        self.assertNotIn("Alarm marker", self.output.getvalue())
        with patch.object(sys, "argv", args + ["--alarm-after", "5"]):
            runpy.run_path(phone_trial.__file__, run_name="__main__")
        text = self.output.getvalue()
        self.assertIn("Elapsed: 302617 ms", text)
        self.assertIn("+12 ms", text)
        for value in ("2026", "NOTE", str(self.path)):
            self.assertNotIn(value, text)

    def test_snooze_command_requires_a_countdown_and_prints_both_differences(self) -> None:
        self.path.write_text(snoozed().getvalue(), encoding="utf8", newline="")
        args = ["phone_trial.py", str(self.path), "--snooze", "1"]
        with patch.object(sys, "argv", args), self.assertRaises(SystemExit):
            phone_trial.main()
        self.assertIn("--alarm-after", self.errors.getvalue())
        self.assertEqual("", self.output.getvalue())
        with patch.object(sys, "argv", args + ["--alarm-after", "5"]):
            phone_trial.main()
        text = self.output.getvalue()
        self.assertIn("countdown: +213 ms", text)
        self.assertIn("snooze: -25 ms", text)
        self.assertNotIn("CLOCK", text)
        self.assertNotIn(str(self.path), text)

    def test_a_different_snooze_fails_without_suggesting_that_the_alarm_passed(self) -> None:
        self.path.write_text(snoozed("4").getvalue(), encoding="utf8", newline="")
        args = ["phone_trial.py", str(self.path), "--alarm-after", "5", "--snooze", "5"]
        with patch.object(sys, "argv", args), self.assertRaises(SystemExit) as error:
            phone_trial.main()
        self.assertEqual(2, error.exception.code)
        self.assertEqual("", self.output.getvalue())
        self.assertIn("recorded snooze duration", self.errors.getvalue())

    def test_invalid_files_fail_without_echoing_their_contents(self) -> None:
        args = ["phone_trial.py", str(self.path)]
        for raw in (None, b"private", b"\xff", b'"unterminated'):
            if raw is not None:
                self.path.write_bytes(raw)
            with patch.object(sys, "argv", args), self.assertRaises(SystemExit) as error:
                phone_trial.main()
            self.assertEqual(2, error.exception.code)
        self.assertEqual("", self.output.getvalue())
        self.assertNotIn("private", self.errors.getvalue())
        self.assertNotIn(str(self.path), self.errors.getvalue())
