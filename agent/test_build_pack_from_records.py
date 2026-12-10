#!/usr/bin/env python3
"""Regression tests for records.json -> app pack conversion."""
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_pack_from_records


RECORDS = {
    "release": {"version": "0.3.0", "version_code": 9, "effective_as_of": "2026-12-10"},
    "documents": [{
        "id": "ru-constitution",
        "title": "Конституция Российской Федерации",
        "document_type": "constitution",
        "number": "",
        "articles": [
            {"ordinal": 1, "number": "1", "title": "Основы", "body": "Статья 1\nТекст."},
            {"ordinal": 2, "number": "1", "title": "Повтор", "body": "Статья 1\nДубль."},
        ],
    }],
}


class BuildPackTests(unittest.TestCase):
    def _write(self, root: Path) -> Path:
        path = root / "records.json"
        path.write_text(json.dumps(RECORDS, ensure_ascii=False), encoding="utf-8")
        return path

    def test_maps_document_and_article_ids_to_app_catalog(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = self._write(Path(temporary))
            _, (documents, articles), unchanged = build_pack_from_records.build(path, None)
        self.assertFalse(unchanged)
        self.assertEqual("const", documents[0]["id"])
        self.assertEqual("minjust_single_source", documents[0]["verification_status"])
        self.assertEqual(["const-1", "const-1-2"], [a["id"] for a in articles])
        self.assertEqual(["const", "const"], [a["document_id"] for a in articles])

    def test_previous_pack_with_same_content_is_unchanged(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            path = self._write(root)
            _, (documents, articles), _ = build_pack_from_records.build(path, None)
            previous = root / "previous.json"
            previous.write_text(
                json.dumps({"version": 8, "documents": documents, "articles": articles}),
                encoding="utf-8",
            )
            _, _, unchanged = build_pack_from_records.build(path, previous)
        self.assertTrue(unchanged)

    def test_empty_body_is_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = self._write(Path(temporary))
            data = json.loads(path.read_text(encoding="utf-8"))
            data["documents"][0]["articles"][0]["body"] = "  "
            path.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "empty body"):
                build_pack_from_records.build(path, None)


if __name__ == "__main__":
    unittest.main()
