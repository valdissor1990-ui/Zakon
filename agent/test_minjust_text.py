import unittest

from minjust_text import html_field_to_text


class MinjustHtmlToTextTests(unittest.TestCase):
    def test_superscript_subarticle_in_heading(self):
        html = (
            '<p><span style="font-size:12pt">Статья 8</span>'
            '<span style="font-size:6pt; vertical-align:super">2</span>'
            '<span style="font-size:12pt">. Нарушение правил</span></p>'
        )
        self.assertTrue(html_field_to_text(html).startswith("Статья 8.2. Нарушение правил"))

    def test_superscript_in_heading_without_dot_separator(self):
        html = '<p>Статья 15<span style="vertical-align:2.5pt">33</span>. Текст</p>'
        self.assertTrue(html_field_to_text(html).startswith("Статья 15.33. Текст"))

    def test_nested_span_does_not_end_superscript(self):
        html = (
            '<p>Статья 126<span style="vertical-align:super">'
            '<span style="font-weight:bold">1</span></span>. Жильё</p>'
        )
        self.assertTrue(html_field_to_text(html).startswith("Статья 126.1. Жильё"))

    def test_slash_and_backslash_are_normalised(self):
        html = "<p>Статья 148\\1. Наследование</p><p>Статья 345/1. Залог</p>"
        text = html_field_to_text(html)
        self.assertIn("Статья 148.1.", text)
        self.assertIn("Статья 345.1.", text)

    def test_body_superscript_stays_readable(self):
        html = (
            '<p>В силу статьи 15.33'
            '<span style="font-size:6pt; vertical-align:super">2</span> КоАП.</p>'
        )
        self.assertIn("статьи 15.33\u00b2", html_field_to_text(html))

    def test_plain_paragraph_is_not_changed(self):
        html = "<p>1. Текст без разметки.</p>"
        self.assertEqual("1. Текст без разметки.\n", html_field_to_text(html))


if __name__ == "__main__":
    unittest.main()
