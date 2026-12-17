#!/usr/bin/env python3
"""Convert Minjust search HTML fields to plain text without rewriting the law.

The portal keeps sub-article digits in superscript spans (``8.2`` + ``1``,
``25`` + ``13-`` + ``1``).  Flattening those spans loses the separator and
creates phantom headings like ``8.21`` or ``2513-1``.  This converter keeps
the separator, normalises ``/``, ``\\`` and repeated dots, and renders
superscripts outside headings as Unicode superscripts so wording is intact.
"""
from __future__ import annotations

import re
from html.parser import HTMLParser

SUPERSCRIPT_MAP = str.maketrans("0123456789-.", "\u2070\u00b9\u00b2\u00b3\u2074\u2075\u2076\u2077\u2078\u2079\u207b\u00b7")
_SUP_STYLE = re.compile(r"vertical-align:\s*(super|([0-9.]+)pt)", re.IGNORECASE)
_HEADING = re.compile(r"^\s*Статья\s", re.IGNORECASE)
_NUMBER = re.compile(r"(?mi)^(Статья[ \t]+)([0-9](?:[0-9./\\-]*[0-9])?)")


def _is_superscript(tag: str, style: str) -> bool:
    if tag == "sup":
        return True
    match = _SUP_STYLE.search(style)
    if not match:
        return False
    if match.group(1).lower() == "super":
        return True
    return float(match.group(2)) > 0


class _MinjustHtml(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.paragraphs: list[str] = []
        self.buffer: list[str] = []
        self.raw: list[str] = []
        self.superscript = 0
        self.sup_stack: list[bool] = []
        self.skip = 0

    def _heading(self) -> bool:
        return bool(_HEADING.match("".join(self.raw)))

    def handle_starttag(self, tag: str, attrs) -> None:
        attributes = dict(attrs)
        if tag in ("style", "script", "head", "title"):
            self.skip += 1
        elif tag == "p":
            self.buffer = []
            self.raw = []
        elif tag in ("span", "sup"):
            is_sup = _is_superscript(tag, attributes.get("style", ""))
            self.sup_stack.append(is_sup)
            if is_sup:
                self.superscript += 1
        elif tag == "br":
            self.buffer.append("\n")
            self.raw.append("\n")
        elif tag == "tr":
            self.buffer.append("\n")
            self.raw.append("\n")

    def handle_endtag(self, tag: str) -> None:
        if tag in ("style", "script", "head", "title"):
            self.skip = max(0, self.skip - 1)
        elif tag == "p":
            text = re.sub(r"\s+", " ", "".join(self.buffer)).strip()
            if text and text != "\u00a0":
                self.paragraphs.append(text)
            self.buffer = []
            self.raw = []
        elif tag in ("span", "sup"):
            if self.sup_stack and self.sup_stack.pop():
                self.superscript = max(0, self.superscript - 1)
        elif tag in ("td", "th"):
            self.buffer.append("\t")
            self.raw.append("\t")

    def handle_data(self, data: str) -> None:
        if self.skip:
            return
        if not self.superscript:
            self.buffer.append(data)
            self.raw.append(data)
            return
        content = re.sub(r"\s+", "", data)
        if not content:
            return
        if self._heading():
            last = "".join(self.buffer).rstrip()
            if content[0].isdigit() and last and last[-1].isdigit():
                self.buffer.append("." + content)
            else:
                self.buffer.append(content)
            self.raw.append(" ")
        else:
            self.buffer.append(content.translate(SUPERSCRIPT_MAP))


def _normalise_number(match: re.Match[str]) -> str:
    number = match.group(2).replace("/", ".").replace("\\", ".")
    number = re.sub(r"\.{2,}", ".", number).replace("-.", "-")
    return f"{match.group(1)}{number}"


def html_field_to_text(field: str) -> str:
    """Return plain text for ``document_text_tag``; never alters legal wording."""
    parser = _MinjustHtml()
    parser.feed(field or "")
    text = "\n".join(parser.paragraphs)
    text = _NUMBER.sub(_normalise_number, text)
    return text.strip() + "\n"
