import tempfile
import unittest
from pathlib import Path
from unittest import mock

import auto_fill


class CapturePreflightTests(unittest.TestCase):
    def run_step(self, reachable, proxy_file=None):
        with tempfile.TemporaryDirectory() as temporary, \
                mock.patch.object(auto_fill, "host_reachable", return_value=reachable), \
                mock.patch.object(auto_fill, "EVIDENCE", Path(temporary)), \
                mock.patch.object(auto_fill, "run") as run:
            auto_fill.step_capture(proxy_file)
        return run

    def test_blocked_network_skips_both_captures(self):
        run = self.run_step(False)
        run.assert_not_called()

    def test_reachable_network_captures_both(self):
        run = self.run_step(True)
        self.assertEqual(2, run.call_count)

    def test_proxy_still_captures_api_and_http_when_direct_api_is_blocked(self):
        run = self.run_step(False, proxy_file="proxies.txt")
        self.assertEqual(2, run.call_count)
        api_command = run.call_args_list[0].args[0]
        self.assertIn("capture_minjust_search.py", " ".join(api_command))
        self.assertIn("--proxy-file", api_command)
        self.assertEqual("proxies.txt", api_command[api_command.index("--proxy-file") + 1])

    def test_pin_mismatch_fails_the_pipeline(self):
        with tempfile.TemporaryDirectory() as temporary, \
                mock.patch.object(auto_fill, "host_reachable", return_value=True), \
                mock.patch.object(auto_fill, "EVIDENCE", Path(temporary)), \
                mock.patch.object(auto_fill, "run") as run:
            run.return_value.returncode = 2
            with self.assertRaisesRegex(SystemExit, "pin mismatch"):
                auto_fill.step_capture(None)

    def test_capture_failure_keeps_previous_evidence(self):
        with tempfile.TemporaryDirectory() as temporary, \
                mock.patch.object(auto_fill, "host_reachable", return_value=True), \
                mock.patch.object(auto_fill, "EVIDENCE", Path(temporary)), \
                mock.patch.object(auto_fill, "run") as run:
            run.return_value.returncode = 1
            auto_fill.step_capture(None)


class StepPackTests(unittest.TestCase):
    def test_pack_guard_sees_the_previous_pack(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            pack = root / "content" / "updates" / "pack.json"
            pack.parent.mkdir(parents=True)
            pack.write_text("{}", encoding="utf-8")
            with mock.patch.object(auto_fill, "ROOT", root), \
                    mock.patch.object(auto_fill, "run") as run:
                run.return_value.returncode = 0
                auto_fill.step_pack()
        command = run.call_args.args[0]
        self.assertIn("--previous-pack", command)
        self.assertEqual(str(pack), command[command.index("--previous-pack") + 1])

    def test_pack_guard_is_skipped_without_a_previous_pack(self):
        with tempfile.TemporaryDirectory() as temporary, \
                mock.patch.object(auto_fill, "ROOT", Path(temporary)), \
                mock.patch.object(auto_fill, "run") as run:
            run.return_value.returncode = 0
            auto_fill.step_pack()
        self.assertNotIn("--previous-pack", run.call_args.args[0])

    def test_unchanged_pack_is_not_a_failure(self):
        with tempfile.TemporaryDirectory() as temporary, \
                mock.patch.object(auto_fill, "ROOT", Path(temporary)), \
                mock.patch.object(auto_fill, "run") as run:
            run.return_value.returncode = 3
            auto_fill.step_pack()

    def test_refused_pack_fails_the_run(self):
        with tempfile.TemporaryDirectory() as temporary, \
                mock.patch.object(auto_fill, "ROOT", Path(temporary)), \
                mock.patch.object(auto_fill, "run") as run:
            run.return_value.returncode = 1
            with self.assertRaisesRegex(SystemExit, "exit code 1"):
                auto_fill.step_pack()


if __name__ == "__main__":
    unittest.main()
