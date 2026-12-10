import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import capture_minjust_search


class PreflightTests(unittest.TestCase):
    def test_skips_when_portal_unreachable(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            intake = root / "intake.json"
            intake.write_text(json.dumps({"sources": [{
                "key": "api_gk",
                "capture_adapter": "minjust_search_api",
                "api_document_id": "X",
                "official_url": "https://pravo-search.minjust.ru/bigs/showDocument.action",
            }]}), encoding="utf-8")
            argv = [
                "capture_minjust_search.py",
                "--intake", str(intake),
                "--evidence", str(root / "evidence"),
                "--extracted", str(root / "extracted"),
            ]
            with mock.patch.object(
                capture_minjust_search.socket, "create_connection", side_effect=OSError("blocked")
            ), mock.patch.object(capture_minjust_search, "capture") as capture, \
                    mock.patch("sys.argv", argv):
                self.assertEqual(0, capture_minjust_search.main())
            capture.assert_not_called()


if __name__ == "__main__":
    unittest.main()
