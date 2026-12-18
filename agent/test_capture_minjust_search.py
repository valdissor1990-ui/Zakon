import base64
import json
import os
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


class HeadingCorrectionTests(unittest.TestCase):
    def test_fixes_394_heading_only_for_advocacy_law(self):
        text = "Статья 39.3. Один\nСтатья 394. Два\n"
        self.assertEqual(
            "Статья 39.3. Один\nСтатья 39.4. Два\n",
            capture_minjust_search.apply_heading_corrections("api_adv", text),
        )
        self.assertEqual(text, capture_minjust_search.apply_heading_corrections("api_uk", text))


class ProxyConnectionTests(unittest.TestCase):
    def test_builds_authenticated_connect_tunnel_to_the_api(self):
        class RecordingConnection:
            def __init__(self, host, port, timeout=None, context=None):
                self.host, self.port, self.tunnel = host, port, None

            def set_tunnel(self, host, port, headers=None):
                self.tunnel = (host, port, headers)

        with mock.patch.object(
            capture_minjust_search.http.client, "HTTPSConnection", RecordingConnection
        ):
            connection = capture_minjust_search._connection(
                "http://user:p%40ss@proxy.example:8080", 10, object()
            )
        self.assertEqual(("proxy.example", 8080), (connection.host, connection.port))
        self.assertEqual(
            (capture_minjust_search.API_HOST, 443, {"Proxy-Authorization":
             "Basic " + base64.b64encode(b"user:p@ss").decode()}),
            connection.tunnel,
        )

    def test_rejects_non_http_proxy_scheme(self):
        with self.assertRaisesRegex(RuntimeError, "Unsupported proxy"):
            capture_minjust_search._connection("socks5://proxy.example:1080", 10, object())


class PreflightTests(unittest.TestCase):
    def setUp(self):
        patcher = mock.patch.dict(os.environ, {
            "PROXY_LIST_FILE": "", "PROXY_LIST": "", "HTTPS_PROXY": "", "HTTP_PROXY": "",
        })
        patcher.start()
        self.addCleanup(patcher.stop)

    def _intake(self, root: Path) -> Path:
        intake = root / "intake.json"
        intake.write_text(json.dumps({"sources": [{
            "key": "api_gk",
            "capture_adapter": "minjust_search_api",
            "api_document_id": "X",
            "official_url": "https://pravo-search.minjust.ru/bigs/showDocument.action",
        }]}), encoding="utf-8")
        return intake

    def test_skips_when_portal_unreachable(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            intake = self._intake(root)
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

    def test_proxy_skips_direct_probe_and_captures(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            intake = self._intake(root)
            proxy_file = root / "proxies.txt"
            proxy_file.write_text("http://127.0.0.1:8080\n", encoding="utf-8")
            argv = [
                "capture_minjust_search.py",
                "--intake", str(intake),
                "--evidence", str(root / "evidence"),
                "--extracted", str(root / "extracted"),
                "--proxy-file", str(proxy_file),
            ]
            with mock.patch.object(
                capture_minjust_search.socket, "create_connection",
                side_effect=AssertionError("direct probe must be skipped with a proxy"),
            ), mock.patch.object(
                capture_minjust_search, "capture",
                return_value={"changed": False, "document_edition": "test edition"},
            ) as capture, mock.patch("sys.argv", argv):
                self.assertEqual(0, capture_minjust_search.main())
            capture.assert_called_once()
            self.assertTrue(capture.call_args.kwargs["proxy_pool"].has_proxies())


if __name__ == "__main__":
    unittest.main()
