"""Regression tests for the live Quick Tunnel retry in verify_packages.py.

Run: python -m unittest desktop/test_verify_packages.py
"""
import subprocess
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace

sys.path.insert(0, str(Path(__file__).parent))
import verify_packages as vp  # noqa: E402


def result(code, out="", err=""):
    return SimpleNamespace(returncode=code, stdout=out, stderr=err)


class Sequence:
    def __init__(self, *outcomes):
        self.outcomes = list(outcomes)
        self.calls = 0

    def __call__(self, *args, **kwargs):
        self.calls += 1
        outcome = self.outcomes.pop(0)
        if isinstance(outcome, Exception):
            raise outcome
        return outcome


GOOD = result(0, "Quick Tunnel live smoke passed")
BLIP = result(1, "", "java.net.SocketException: Network is unreachable")


class LiveCheckRetry(unittest.TestCase):
    def run_check(self, runner):
        sleeps = []
        out = vp.run_live_check("launcher", {}, ".", runner=runner, sleep=sleeps.append)
        return out, sleeps

    def test_passes_first_time_without_sleeping(self):
        runner = Sequence(GOOD)
        _, sleeps = self.run_check(runner)
        self.assertEqual((runner.calls, sleeps), (1, []))

    def test_retries_a_network_blip_then_passes(self):
        runner = Sequence(BLIP, BLIP, GOOD)
        _, sleeps = self.run_check(runner)
        self.assertEqual((runner.calls, sleeps), (3, [20, 45]))

    def test_gives_up_after_three_blips(self):
        runner = Sequence(BLIP, BLIP, BLIP)
        with self.assertRaisesRegex(RuntimeError, "after 3 attempts"):
            self.run_check(runner)
        self.assertEqual(runner.calls, 3)

    def test_a_real_failure_is_not_retried(self):
        runner = Sequence(result(1, "unauthorized request was accepted", ""))
        with self.assertRaisesRegex(RuntimeError, "unauthorized request was accepted"):
            self.run_check(runner)
        self.assertEqual(runner.calls, 1)

    def test_a_timeout_counts_as_transient(self):
        runner = Sequence(subprocess.TimeoutExpired("x", 720), GOOD)
        _, sleeps = self.run_check(runner)
        self.assertEqual((runner.calls, sleeps), (2, [20]))


if __name__ == "__main__":
    unittest.main()
