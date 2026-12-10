#!/usr/bin/env python3
"""Build review/auto article-index from extracted official text.

Slices the captured original only — never invents legal wording.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
from datetime import date
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ARTICLE_RE = re.compile(
    r"(?m)^[ \t]*(Статья[ \t]+(?:\d+(?:\.\d+)*(?:-\d+)*|[0-9]+(?:\s*[¹²³⁴⁵⁶⁷⁸⁹⁰])?))"
    r"(?:[ \t]*[.\u2014:\u2013-]?[ \t]*(.*))?$",
    re.IGNORECASE,
)
MONTHS = {
    "января": 1, "февраля": 2, "марта": 3, "апреля": 4, "мая": 5, "июня": 6,
    "июля": 7, "августа": 8, "сентября": 9, "октября": 10, "ноября": 11, "декабря": 12,
}
FUTURE_RE = re.compile(r"вступ\w*\s+в\s+силу\s+с\s+(\d{1,2})\s+([а-яё]+)\s+(\d{4})", re.IGNORECASE)


def is_future_edition(block: str, today: date) -> bool:
    """True when the block is the portal's not-yet-effective duplicate."""
    head = block[:800]
    if "новой ред" not in head.lower():
        return False
    match = FUTURE_RE.search(head)
    if not match:
        return False
    month = MONTHS.get(match.group(2).lower())
    if not month:
        return False
    try:
        return date(int(match.group(3)), month, int(match.group(1))) > today
    except ValueError:
        return False


def select_current(blocks: list[dict], today: date) -> tuple[list[dict], list[dict]]:
    """Keep one current text per article number.

    The portal appends the newer edition after the older one.  Future editions
    are dropped by their stated effective date; otherwise the last block wins.
    """
    groups: dict[str, list[dict]] = {}
    for block in blocks:
        groups.setdefault(block["number"], []).append(block)
    kept: list[dict] = []
    dropped: list[dict] = []
    for group in groups.values():
        if len(group) == 1:
            kept.append(group[0])
            continue
        current = [block for block in group if not block["future"]]
        chosen = current[-1] if current else group[0]
        kept.append(chosen)
        for block in group:
            if block is chosen:
                continue
            dropped.append({
                "number": block["number"],
                "ordinal": block["ordinal"],
                "reason": "future_edition" if block["future"] else "superseded_duplicate",
            })
    kept.sort(key=lambda block: block["start"])
    return kept, dropped


def _heading_with_continuation(heading: str, block: str) -> str:
    """Join heading lines the portal wraps: continuations start lowercase."""
    parts = [heading] if heading else []
    for line in block.split("\n")[1:4]:
        candidate = line.strip()
        if not candidate or not candidate[0].islower():
            break
        parts.append(candidate)
    return " ".join(parts).strip()


def sha256_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def sha256_text(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def build_index(
    *,
    text_path: Path,
    document_id: str,
    document_title: str,
    source_meta: dict,
    output_path: Path,
) -> int:
    text = text_path.read_text(encoding="utf-8")
    matches = list(ARTICLE_RE.finditer(text))
    if len(matches) < 2:
        raise SystemExit(
            f"{text_path}: too few article headings ({len(matches)}); refusing auto-index"
        )

    blocks = []
    for i, match in enumerate(matches):
        end = matches[i + 1].start() if i + 1 < len(matches) else len(text)
        number_heading = match.group(1).strip()
        number = number_heading.split(None, 1)[1].strip() if " " in number_heading else number_heading
        block = text[match.start():end].strip()
        blocks.append({
            "ordinal": i + 1,
            "number": number,
            "heading": _heading_with_continuation((match.group(2) or "").strip(), block),
            "start": match.start(),
            "end": end,
            "future": is_future_edition(block, date.today()),
        })
    blocks, dropped = select_current(blocks, date.today())

    articles = []
    for i, block in enumerate(blocks):
        articles.append({
            "ordinal": i + 1,
            "number": block["number"],
            "heading": block["heading"],
            "start_char": block["start"],
            "end_char": block["end"],
            "source_excerpt_characters": block["end"] - block["start"],
            "numbered_item_line_candidates": 0,
            "lettered_item_line_candidates": 0,
            "third_party_annotation_marker_lines": [],
            "amendment_editorial_marker_lines": [],
        })

    index = {
        "schema_version": 1,
        "artifact_type": "auto_article_boundary_index",
        "document_id": document_id,
        "document_title": document_title,
        "status": "auto_from_official_capture",
        "source": {
            "source_key": source_meta.get("key") or source_meta.get("source_key"),
            "registry_id": source_meta.get("registry_id", "minjust_official_documents"),
            "official_url": source_meta.get("official_url"),
            "retrieved_at": source_meta.get("retrieved_at"),
            "byte_length": source_meta.get("byte_length"),
            "sha256": source_meta.get("sha256"),
            "extracted_file": text_path.name,
            "extracted_sha256": sha256_text(text),
        },
        "extracted_text": {
            "characters": len(text),
            "raw_article_heading_candidates": len(matches),
            "article_heading_candidates": len(articles),
            "annotation_marker_count": 0,
        },
        "deduplicated_headings": dropped,
        "limitations": [
            "Boundaries detected automatically from Статья N headings in the captured official text.",
            "Does not certify completeness of amendments after the source revision date.",
            "ConsultantPlus-style notes, if present in the source, are retained in article bodies.",
        ],
        "annotation_markers": [],
        "articles": articles,
    }
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(json.dumps(index, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Indexed {document_id}: {len(articles)} articles → {output_path}")
    return len(articles)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--text", type=Path, required=True)
    parser.add_argument("--document-id", required=True)
    parser.add_argument("--document-title", required=True)
    parser.add_argument("--source-key", required=True)
    parser.add_argument("--official-url", required=True)
    parser.add_argument("--sha256", required=True)
    parser.add_argument("--retrieved-at", default="")
    parser.add_argument("--byte-length", type=int, default=0)
    parser.add_argument("--registry-id", default="minjust_official_documents")
    parser.add_argument(
        "--output",
        type=Path,
        default=None,
        help="Default: content/extracted/{source_key}.article-index.json",
    )
    args = parser.parse_args()
    out = args.output or (ROOT / "content" / "extracted" / f"{args.source_key}.article-index.json")
    meta = {
        "key": args.source_key,
        "registry_id": args.registry_id,
        "official_url": args.official_url,
        "sha256": args.sha256,
        "retrieved_at": args.retrieved_at,
        "byte_length": args.byte_length,
    }
    build_index(
        text_path=args.text,
        document_id=args.document_id,
        document_title=args.document_title,
        source_meta=meta,
        output_path=out,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
