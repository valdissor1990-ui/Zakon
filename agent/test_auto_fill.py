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

    def test_proxy_still_captures_http_when_the_api_is_blocked(self):
        run = self.run_step(False, proxy_file="proxies.txt")
        self.assertEqual(1, run.call_count)


if __name__ == "__main__":
    unittest.main()
