import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import capture_minjust_search


class _FakeSocket:
    def getpeercert(self, binary_form=False):
        return b"not-the-pinned-cert"


class _FakeConnection:
    def __init__(self, *args, **kwargs):
        self.sock = _FakeSocket()

    def connect(self):
        pass

    def request(self, *args, **kwargs):
        pass

    def getresponse(self):
        raise AssertionError("request must not be sent after a pin mismatch")

    def close(self):
        pass


class PinTests(unittest.TestCase):
    def test_rejects_unpinned_certificate(self):
        with mock.patch.object(
            capture_minjust_search.http.client, "HTTPSConnection", _FakeConnection
        ):
            with self.assertRaisesRegex(RuntimeError, "pin mismatch"):
                capture_minjust_search._post(b"{}", 1)

    def test_pin_mismatch_is_not_retried(self):
        source = {"key": "api_gk", "api_document_id": "X"}
        with mock.patch.object(
            capture_minjust_search,
            "_post",
            side_effect=capture_minjust_search.PinMismatch("pin mismatch"),
        ), mock.patch.object(
            capture_minjust_search.time, "sleep",
            side_effect=AssertionError("must not retry a pin mismatch"),
        ):
            with self.assertRaises(capture_minjust_search.PinMismatch):
                capture_minjust_search.capture(source, Path("."), Path("."), 1)

    def test_pin_mismatch_stops_the_run(self):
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
                capture_minjust_search.socket, "create_connection"
            ), mock.patch.object(
                capture_minjust_search, "capture",
                side_effect=capture_minjust_search.PinMismatch("pin mismatch"),
            ), mock.patch("sys.argv", argv):
                self.assertEqual(2, capture_minjust_search.main())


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
