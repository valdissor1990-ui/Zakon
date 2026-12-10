import json
import tempfile
import unittest
from datetime import date
from pathlib import Path

from auto_index_articles import build_index, is_future_edition, select_current


TODAY = date(2026, 12, 10)


class CurrentEditionSelectionTests(unittest.TestCase):
    def test_future_edition_is_recognised(self):
        block = (
            "Статья 202. Свидетельство о квалификации\n"
            "<В новой ред. Федерального закона от 29 декабря 2025 N 529-ФЗ "
            "(изменения вступают в силу с 1 марта 2028 г.)>\n1. Текст."
        )
        self.assertTrue(is_future_edition(block, TODAY))

    def test_past_edition_is_not_future(self):
        block = (
            "Статья 860.3. Договор\n"
            "<В новой ред. Федерального закона от 26 июля 2017 N 212-ФЗ "
            "(изменения вступают в силу с 1 июня 2018 г.)>\n1. Текст."
        )
        self.assertFalse(is_future_edition(block, TODAY))

    def test_current_block_is_kept_and_future_duplicate_dropped(self):
        blocks = [
            {"ordinal": 1, "number": "202", "start": 0, "future": False},
            {"ordinal": 2, "number": "202", "start": 100, "future": True},
        ]
        kept, dropped = select_current(blocks, TODAY)
        self.assertEqual([1], [block["ordinal"] for block in kept])
        self.assertEqual([{"number": "202", "ordinal": 2, "reason": "future_edition"}], dropped)

    def test_last_effective_duplicate_wins(self):
        blocks = [
            {"ordinal": 1, "number": "242.1", "start": 0, "future": False},
            {"ordinal": 2, "number": "242.1", "start": 100, "future": False},
            {"ordinal": 3, "number": "242.2", "start": 200, "future": False},
        ]
        kept, dropped = select_current(blocks, TODAY)
        self.assertEqual([2, 3], [block["ordinal"] for block in kept])
        self.assertEqual([{"number": "242.1", "ordinal": 1, "reason": "superseded_duplicate"}], dropped)

    def test_wrapped_heading_is_joined(self):
        text = (
            "Статья 2. Обеспечение условий для\n"
            "осуществления права на жилище\n"
            "1. Органы власти обеспечивают условия.\n"
            "Статья 3. Неприкосновенность жилища\n"
            "1. Никто не вправе проникать в жилище.\n"
        )
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            text_path = root / "zhk.txt"
            text_path.write_text(text, encoding="utf-8")
            output = root / "index.json"
            build_index(
                text_path=text_path,
                document_id="ru-housing-code",
                document_title="Жилищный кодекс",
                source_meta={"key": "api_zhk", "sha256": "a" * 64},
                output_path=output,
            )
            index = json.loads(output.read_text(encoding="utf-8"))
        self.assertEqual(
            "Обеспечение условий для осуществления права на жилище",
            index["articles"][0]["heading"],
        )
        self.assertEqual(2, len(index["articles"]))


if __name__ == "__main__":
    unittest.main()
