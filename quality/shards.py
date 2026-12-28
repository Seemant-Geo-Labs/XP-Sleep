"""Keep successful AndroidJUnitRunner shards private until the entire suite passes."""
from __future__ import annotations

import hashlib
import re
import shutil
from pathlib import Path


def test_count(output: str) -> int:
    if "FAILURES!!!" in output or "INSTRUMENTATION_FAILED" in output or "INSTRUMENTATION_RESULT: shortMsg" in output:
        return 0
    match = re.search(r"^OK \(([1-9]\d*) tests?\)\s*$", output, re.MULTILINE)
    return int(match[1]) if match else 0


def validate_execution(raw: bytes) -> None:
    if not raw.startswith(b"\x01\xc0\xc0") or len(raw) < 1000:
        raise RuntimeError("No usable Android coverage. Build both APKs with -Pcoverage=true.")


class Shards:
    def __init__(self, root: Path, count: int):
        self.root = root
        self.count = count

    def start(self, identity: str, resume: bool) -> None:
        stamp = self.root / "run.txt"
        spec = f"{self.count}\n{identity}"
        if resume:
            if not stamp.is_file() or stamp.read_text(encoding="utf8") != spec:
                raise ValueError("No matching partial run. Use the same APKs, device and shard count or omit --resume.")
            return
        self.root.mkdir(parents=True, exist_ok=True)
        stamp.unlink(missing_ok=True)
        for path in self.root.glob("*.passed"):
            path.unlink()
        stamp.write_text(spec, encoding="utf8")

    def options(self, index: int) -> list[str]:
        return ["-e", "numShards", str(self.count), "-e", "shardIndex", str(index)]

    def log(self, index: int) -> Path:
        return self.root / f"{index}.txt"

    def _digest(self, index: int, raw: bytes) -> str:
        return hashlib.sha256(self.log(index).read_bytes() + raw).hexdigest()

    def completed(self, index: int) -> bool:
        stem = self.log(index)
        stamp, data = stem.with_suffix(".passed"), stem.with_suffix(".ec")
        if not (stamp.is_file() and data.is_file() and stem.is_file()):
            return False
        valid = stamp.read_bytes() == self._digest(index, data.read_bytes()).encode("ascii")
        if not valid:
            stamp.unlink()
        return valid

    def record(self, index: int, raw: bytes) -> None:
        log = self.log(index)
        validate_execution(raw)
        if not test_count(log.read_text(encoding="utf8", errors="replace")):
            raise RuntimeError(f"Shard {index} has no successful tests.")
        log.with_suffix(".ec").write_bytes(raw)
        log.with_suffix(".passed").write_text(self._digest(index, raw), encoding="ascii")

    def publish(self, primary: Path, extras: Path | None, report: Path) -> int:
        if not all(self.completed(index) for index in range(self.count)):
            raise RuntimeError("Incomplete Android suite. Check the device and resume the remaining shards.")
        logs = [self.log(i).read_text(encoding="utf8", errors="replace") for i in range(self.count)]
        total = sum(map(test_count, logs))
        report.parent.mkdir(parents=True, exist_ok=True)
        report.write_text("\n".join(logs) + f"\nPassed: {total} tests in {self.count} shards\n", encoding="utf8")
        temporary = primary.with_suffix(".pending")
        if extras is None:
            # JaCoCo reads successive execution streams. Publish every shard of the
            # additional device in one file, keeping the main device's shards intact.
            with temporary.open("wb") as output:
                for i in range(self.count):
                    with self.log(i).with_suffix(".ec").open("rb") as raw:
                        shutil.copyfileobj(raw, output)
        else:
            for i in range(1, self.count):
                shutil.copyfile(self.log(i).with_suffix(".ec"), extras / f"shard-{i}.ec")
            shutil.copyfile(self.log(0).with_suffix(".ec"), temporary)
        # Gradle requires this file. Publish it last so a partial run can never look complete.
        temporary.replace(primary)
        return total
