"""Check one XP-Sleep tracking timeline locally. Report elapsed times and counts only."""
from __future__ import annotations

import argparse
import csv
import re
from collections import Counter
from collections.abc import Iterable
from dataclasses import dataclass, field
from pathlib import Path

MAX_MS = 48 * 60 * 60 * 1000
MAX_INTERVALS = 6000
MAX_EVENTS = 4000
MAX_ROWS = 2 * MAX_INTERVALS + MAX_EVENTS + 1  # One gap per interval and one after the last.
READINGS = {
    "motion": (0, 100), "sonar": (0, 100), "heart_bpm": (20, 250), "oxygen_percent": (1, 100),
    "hrv_rmssd_ms": (0, 5000), "breaths_per_minute": (1, 80), "light_lux": (0, 1_000_000),
    "noise_dbfs": (-160, 0), "snore_seconds": (0, 86_400),
}
SPARSE = {"MOVE": "motion", "SONAR": "sonar", "HEART": "heart_bpm"}
REQUIRED = {"xp_timeline_version", "source", "kind", "offset_ms", "duration_ms", "local_start", "activity", "original_activity",
            "awake_cause", "event_type", "sparse_signals", "imported_motion", "imported_noise", "imported_stage",
            "snooze_minutes", "confidence_percent", "battery_percent", "charging", *READINGS}
PHASES = {"QUIET", "STILL", "MOVING", "AWAKE", "PAUSED", "UNKNOWN"}
MARKERS = {"START", "STOP", "ALARM", "DISMISS", "SNOOZE", "TIMEOUT"}
EVENTS = MARKERS | {"NOTE", "WAKE", "UNLOCK", "PAUSE", "RESUME", "SNORE", "TALK", "COUGH", "SNEEZE", "BABY",
                    "DOG", "NOISE", "NUDGE", "DREAM", "IMPORT", "GAP", "LAUGH", "CAT", "STEPS", "DOOR", "CLOCK", "POWER"}
CAUSES = {"MOTION", "PULSE", "BOTH", "BRIGHTNESS", "SOUND", "MARKER", "UNLOCK", "SNOOZE"}


def number(value: str, low: int = 0, high: int = MAX_MS) -> int:
    if not re.fullmatch(r"-?[0-9]{1,9}", value) or not low <= int(value) <= high:
        raise ValueError("An elapsed time or reading is outside its allowed range.")
    return int(value)


def check_activity(row: dict[str, str]) -> None:
    phase, original, cause = row["activity"], row["original_activity"], row["awake_cause"]
    if original and (original not in PHASES - {"PAUSED", "UNKNOWN"} or phase not in {"AWAKE", "QUIET"}):
        raise ValueError("Invalid activity correction.")
    if cause and (cause not in CAUSES or (original or phase) != "AWAKE"):
        raise ValueError("An awake cause needs a matching awake interval.")
    if any(row[key] for key in ("imported_motion", "imported_noise", "imported_stage")):
        raise ValueError("Choose a tracked timeline without imported measurements.")


def check_event(row: dict[str, str]) -> int | None:
    """Validate event details and return the requested snooze length, if recorded."""
    event = row["event_type"]
    if row["kind"] != "EVENT":
        if any(row[key] for key in ("event_type", "confidence_percent", "battery_percent", "charging", "snooze_minutes")):
            raise ValueError("Only event rows can contain event details.")
        return None
    if event not in EVENTS or row["activity"]:
        raise ValueError("Invalid event row.")
    snooze = None
    if row["snooze_minutes"]:
        if event != "SNOOZE":
            raise ValueError("Only a snooze can have a snooze duration.")
        snooze = number(row["snooze_minutes"], 1, 60)
    for key in ("confidence_percent", "battery_percent"):
        if row[key]:
            number(row[key], 0, 100)
    if row["charging"] not in {"", "true", "false"}:
        raise ValueError("Invalid charging state.")
    return snooze


@dataclass
class Trial:
    elapsed: int = 0
    intervals: int = 0
    longest_gap: int = 0
    duration: Counter[str] = field(default_factory=Counter)
    readings: Counter[str] = field(default_factory=Counter)
    sparse: Counter[str] = field(default_factory=Counter)
    longest_blank: Counter[str] = field(default_factory=Counter)
    _blank: Counter[str] = field(default_factory=Counter)
    activity_ms: int = 0
    pulse_alone_ms: int = 0
    longest_without_activity: int = 0
    _without_activity: int = 0
    _events: int = 0
    markers: list[tuple[str, int]] = field(default_factory=list)
    _snooze_minutes: int | None = None

    def activity(self, row: dict[str, str], length: int) -> None:
        """Count elapsed time with usable activity readings, independently of estimated sleep."""
        partial = row["sparse_signals"].split("|") if row["sparse_signals"] else []
        present = {key for key, name in SPARSE.items() if row[name]}
        if len(partial) != len(set(partial)) or not present.issuperset(partial):
            raise ValueError("A partial signal needs a corresponding reading.")
        self.sparse.update(SPARSE[k] for k in partial)
        usable = present.difference(partial)
        if usable:
            self.activity_ms += length
            self._without_activity = 0
            if usable == {"HEART"}:
                self.pulse_alone_ms += length
        else:
            self._without_activity += length
            self.longest_without_activity = max(self.longest_without_activity, self._without_activity)

    def signals(self, row: dict[str, str], length: int) -> None:
        if row["activity"] == "PAUSED":
            self._blank.clear()
            self._without_activity = 0
            return
        for name, bounds in READINGS.items():
            if row[name]:
                number(row[name], *bounds)
                self.readings[name] += 1
                self._blank[name] = 0
            else:
                self._blank[name] += length
                self.longest_blank[name] = max(self.longest_blank[name], self._blank[name])
        # The final exported row can end partway through a recorded second.
        if row["snore_seconds"] and (not row["noise_dbfs"] or int(row["snore_seconds"]) > (length + 999) // 1000):
            raise ValueError("Snoring time needs a sound reading and must fit the interval.")
        self.activity(row, length)

    def _event(self, event: str, at: int, length: int, snooze: int | None) -> None:
        self._events += 1
        if length or self._events > MAX_EVENTS:
            raise ValueError("Invalid event row.")
        if event in MARKERS:
            self.markers.append((event, at))
        if event == "SNOOZE":
            self._snooze_minutes = snooze

    def add(self, row: dict[str, str], at: int) -> None:
        kind, phase = row["kind"], row["activity"]
        length = number(row["duration_ms"])
        check_activity(row)
        snooze = check_event(row)
        if (kind != "INTERVAL" or phase == "PAUSED") and any(row[key] for key in (*READINGS, "sparse_signals")):
            raise ValueError("Only active tracking intervals can contain readings.")
        if kind == "EVENT":
            self._event(row["event_type"], at, length, snooze)
            return
        if not length or at != self.elapsed or at + length > MAX_MS:
            raise ValueError("Intervals and gaps must cover the timeline once, starting at zero.")
        if kind == "GAP" and not phase:
            self.longest_gap = max(self.longest_gap, length)
            self.duration["GAP"] += length
        elif kind == "INTERVAL" and phase in PHASES:
            self.intervals += 1
            if self.intervals > MAX_INTERVALS or length > 86_400_000:
                raise ValueError("Too many intervals or an interval longer than one day.")
            self.duration[phase] += length
        else:
            raise ValueError("Expected a tracking interval or a gap.")
        self.signals(row, length)
        self.elapsed += length

    def _first_delay(self, minutes: int, snoozed: bool) -> int:
        if not 1 <= minutes <= 2880:
            raise ValueError("Enter a countdown of 1 to 2880 minutes.")
        extra = ["SNOOZE", "ALARM"] if snoozed else []
        sequence = ["START", "ALARM", *extra, "DISMISS", "STOP"]
        if [name for name, _ in self.markers] != sequence:
            if snoozed:
                raise ValueError("Include event types for two rings, one snooze and a final dismissal.")
            raise ValueError("Include event types for one alarm dismissed without snoozing or timing out.")
        if self.markers[0][1] != 0 or self.markers[-1][1] != self.elapsed:
            raise ValueError("Use the original, untrimmed session for the countdown check.")
        return self.markers[1][1] - minutes * 60_000

    def alarm_delay(self, minutes: int) -> int:
        """Compare a single fixed countdown with its recorded alarm marker."""
        return self._first_delay(minutes, False)

    def snooze_delays(self, minutes: int, snooze: int) -> tuple[int, int]:
        """Measure the second interval from the snooze action, excluding time spent ringing."""
        first = self._first_delay(minutes, True)
        if not 1 <= snooze <= 60:
            raise ValueError("Enter a snooze duration of 1 to 60 minutes.")
        if self._snooze_minutes != snooze:
            raise ValueError("The recorded snooze duration is missing or differs from the requested duration.")
        (_, pressed), (_, next_ring) = self.markers[2:4]
        return first, next_ring - pressed - snooze * 60_000

    def summary(self) -> str:
        active = self.elapsed - self.duration["PAUSED"]
        lines = [
            f"Elapsed: {self.elapsed} ms across {self.intervals} saved intervals",
            f"Paused or settling: {self.duration['PAUSED']} ms; unmeasured intervals: {self.duration['UNKNOWN']} ms",
            f"Gaps: {self.duration['GAP']} ms total; longest: {self.longest_gap} ms",
            f"Usable activity signal: {self.activity_ms} of {active} ms outside pauses and settling",
            (f"Pulse alone: {self.pulse_alone_ms} ms; longest stretch without a usable signal: "
             f"{self.longest_without_activity} ms"),
            "Intervals with a reading (partial readings included):",
        ]
        for name in READINGS:
            blank = f"longest blank: {self.longest_blank[name]} ms" if self.readings[name] else "no readings"
            lines.append(f"  {name}: {self.readings[name]} ({self.sparse[name]} marked partial); {blank}")
        return "\n".join(lines)


def review(lines: Iterable[str]) -> Trial:
    rows = csv.reader(lines, strict=True)
    header = next(rows, [])
    if set(header) != REQUIRED or len(header) != len(REQUIRED):
        raise ValueError("Choose an XP-Sleep timeline CSV with unique column names.")
    trial = Trial()
    previous = 0
    for index, fields in enumerate(rows, 1):
        if index > MAX_ROWS or len(fields) != len(header):
            raise ValueError("Unexpected number of rows or columns.")
        row = dict(zip(header, fields, strict=True))
        if row["xp_timeline_version"] != "1" or row["source"] != "TRACKED":
            raise ValueError("Choose a version 1 timeline from a tracked session.")
        previous = number(row["offset_ms"], previous)
        trial.add(row, previous)
    if not trial.intervals or previous > trial.elapsed:
        raise ValueError("The timeline needs saved intervals that cover the event times.")
    return trial


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("timeline", type=Path)
    parser.add_argument("--alarm-after", type=int, metavar="MINUTES", help="Compare one fixed countdown with its marker.")
    parser.add_argument("--snooze", type=int, metavar="MINUTES", help="Also compare one snooze with the next ring.")
    args = parser.parse_args()
    if args.snooze is not None and args.alarm_after is None:
        parser.error("Use --snooze with --alarm-after.")
    try:
        with args.timeline.open(encoding="utf-8-sig", newline="") as stream:
            trial = review(stream)
        report = [trial.summary()]
        if args.alarm_after is not None:
            second = None
            if args.snooze is None:
                delay = trial.alarm_delay(args.alarm_after)
            else:
                delay, second = trial.snooze_delays(args.alarm_after, args.snooze)
            report.append(f"Alarm marker minus requested countdown: {delay:+d} ms.")
            if second is not None:
                report.append(f"Second alarm marker minus end of requested snooze: {second:+d} ms.")
            report.append("Check sound and vibration separately.")
        print("\n".join(report))
    except (OSError, UnicodeError, csv.Error):
        parser.error("Could not read the timeline. Use an unmodified UTF-8 CSV export.")
    except ValueError as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
