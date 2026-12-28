"""Exercise crash recovery and reject stale Android coverage without a running emulator."""
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase

import shards


class ShardTest(TestCase):
    def setUp(self) -> None:
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        root = Path(directory.name)
        self.run_path = root / "shards"
        self.primary = root / "device.ec"
        self.extras = root / "coverage"
        self.extras.mkdir()
        self.log = root / "log" / "device.txt"
        self.suite = shards.Shards(self.run_path, 2)

    def record(self, index: int) -> bytes:
        log = self.suite.log(index)
        log.write_text("OK (1 test)" if index == 0 else "Time: 3.0\n\nOK (12 tests)\n", encoding="utf8")
        raw = b"\x01\xc0\xc0" + bytes([index]) * 997
        self.suite.record(index, raw)
        return raw

    def test_resumes_only_after_successful_matching_run(self) -> None:
        self.assertRaises(ValueError, self.suite.start, "A", True)
        self.suite.start("A", False)
        self.assertEqual(["-e", "numShards", "2", "-e", "shardIndex", "0"], self.suite.options(0))
        self.assertFalse(self.suite.completed(0))
        first = self.record(0)
        self.assertRaises(ValueError, self.suite.start, "B", True)
        self.assertRaises(ValueError, shards.Shards(self.run_path, 3).start, "A", True)
        self.suite.start("A", True)
        self.assertTrue(self.suite.completed(0))
        self.assertFalse(self.suite.completed(1))
        self.assertRaises(RuntimeError, self.suite.publish, self.primary, self.extras, self.log)
        self.assertFalse(self.primary.exists())
        second = self.record(1)
        self.assertEqual(13, self.suite.publish(self.primary, self.extras, self.log))
        self.assertEqual(first, self.primary.read_bytes())
        self.assertEqual(second, (self.extras / "shard-1.ec").read_bytes())
        self.assertIn("Passed: 13 tests in 2 shards", self.log.read_text(encoding="utf8"))
        self.suite.start("A", False)
        self.assertFalse(self.suite.completed(0))
        self.assertFalse(self.suite.completed(1))

    def test_corrupt_log_or_execution_requires_a_rerun(self) -> None:
        self.suite.start("A", False)
        self.record(0)
        self.record(1)
        self.suite.log(0).write_text("OK (0 tests)", encoding="utf8")
        self.suite.log(1).with_suffix(".ec").write_bytes(b"")
        self.assertFalse(self.suite.completed(0))
        self.assertFalse(self.suite.completed(1))
        self.assertRaises(RuntimeError, self.suite.record, 0, b"\x01\xc0\xc0" + bytes(1000))
        self.assertRaises(RuntimeError, self.suite.record, 1, b"\x01\xc0\xc0" + bytes(996))
        self.assertRaises(RuntimeError, self.suite.record, 1, bytes(1000))
        self.assertEqual(0, shards.test_count("Failure: OK (1 test)"))
        self.assertEqual(0, shards.test_count("FAILURES!!!\nTests run: 9"))
        self.assertEqual(0, shards.test_count("OK (2 tests)\nFAILURES!!!"))
        self.assertEqual(0, shards.test_count("OK (2 tests)\nINSTRUMENTATION_FAILED: runner"))
        self.assertEqual(0, shards.test_count("OK (2 tests)\nINSTRUMENTATION_RESULT: shortMsg=Process crashed."))
        self.assertEqual(0, shards.test_count("OK (1 test) partial"))
