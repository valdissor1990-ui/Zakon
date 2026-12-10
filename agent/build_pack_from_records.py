#!/usr/bin/env python3
"""Build app-facing content/updates/pack.json + manifest.json from records.json.

Maps record document ids to app catalog ids (const, uk, gpk, koap, kas) so a
pack import replaces seeded HTML-escaped stubs instead of creating duplicates.
Only copies article bodies from records; never invents legal text.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_RECORDS = ROOT / "content" / "records" / "records.json"
DEFAULT_OUTPUT = ROOT / "content" / "updates"
DEFAULT_PACK_URL = (
    "https://raw.githubusercontent.com/valdissor1990-ui/Zakon/main/content/updates/pack.json"
)

# record id -> app catalog id (docIdForCodeId / SeedData ids in the Android client)
APP_DOCUMENT_IDS = {
    "ru-constitution": "const",
    "ru-criminal-code": "uk",
    "ru-civil-procedure-code": "gpk",
    "ru-administrative-offences-code": "koap",
    "ru-code-of-administrative-judicial-procedure": "kas",
    "ru-advocacy-law": "adv",
}

# Records use verification_status approved under the single-source policy.
# Mirror the schema value so the app shows provenance instead of a fake cross-check.
PACK_VERIFICATION_STATUS = "single_source"
PACK_LEGAL_STATUS = "действует"


def article_id(document_id: str, number: str, used: set[str]) -> str:
    base = f"{document_id}-{number.replace('.', '-')}"
    if base not in used:
        used.add(base)
        return base
    # Seven KoAP headings repeat because the source text references an article
    # inside its own body; keep both slices addressable.
    suffix = 2
    while f"{base}-{suffix}" in used:
        suffix += 1
    candidate = f"{base}-{suffix}"
    used.add(candidate)
    return candidate


def build(records_path: Path, previous_pack: Path | None) -> tuple[dict, list[dict], bool]:
    data = json.loads(records_path.read_text(encoding="utf-8"))
    documents = []
    articles = []
    for doc in data.get("documents", []):
        app_id = APP_DOCUMENT_IDS.get(doc["id"], doc["id"])
        documents.append({
            "id": app_id,
            "title": doc.get("title", ""),
            "document_type": doc.get("document_type", "code"),
            "number": doc.get("number", ""),
            "legal_status": PACK_LEGAL_STATUS,
            "verification_status": PACK_VERIFICATION_STATUS,
        })
        used: set[str] = set()
        for article in sorted(doc.get("articles", []), key=lambda a: int(a["ordinal"])):
            body = article.get("body", "").strip()
            if not body:
                raise ValueError(f"{doc['id']} article {article.get('number')}: empty body")
            articles.append({
                "id": article_id(app_id, str(article["number"]), used),
                "document_id": app_id,
                "ordinal": int(article["ordinal"]),
                "number": str(article["number"]),
                "title": article.get("title") or "",
                "body": body,
            })

    unchanged = False
    if previous_pack and previous_pack.is_file():
        previous = json.loads(previous_pack.read_text(encoding="utf-8"))
        unchanged = (
            _content(previous) == _content({"documents": documents, "articles": articles})
        )
    return data, [documents, articles], unchanged


def _content(pack: dict) -> str:
    return json.dumps(
        {"documents": pack.get("documents", []), "articles": pack.get("articles", [])},
        ensure_ascii=False,
        sort_keys=True,
    )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--records", type=Path, default=DEFAULT_RECORDS)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--pack-url", default=DEFAULT_PACK_URL)
    parser.add_argument("--previous-pack", type=Path, default=None)
    parser.add_argument(
        "--version",
        type=int,
        default=None,
        help="Explicit pack version; defaults to records release.version_code",
    )
    args = parser.parse_args()

    records, (documents, articles), unchanged = build(args.records, args.previous_pack)
    if unchanged:
        print("Pack content unchanged; nothing to publish")
        return 3

    release = records.get("release", {})
    version = args.version if args.version is not None else int(release.get("version_code") or 0)
    if version <= 0:
        raise SystemExit("Pack version must be positive (records release.version_code or --version)")
    date = str(release.get("effective_as_of") or "")[:10]
    label = f"{date}: {len(documents)} документов, {len(articles)} статей (Минюст, один источник)".strip()

    pack = {"version": version, "label": label, "documents": documents, "articles": articles}
    args.output.mkdir(parents=True, exist_ok=True)
    pack_path = args.output / "pack.json"
    pack_path.write_text(
        json.dumps(pack, ensure_ascii=False, separators=(",", ":")) + "\n",
        encoding="utf-8",
        newline="\n",
    )

    pack_sha = hashlib.sha256(pack_path.read_bytes()).hexdigest()
    pack_url = f"{args.pack_url}?v={version}"
    manifest = {
        "version": version,
        "label": label,
        "pack_url": pack_url,
        "sha256": pack_sha,
        "note": "Тексты из официальных файлов Минюста России (один источник). Перекрёстная сверка не выполнена; актуальность редакции см. source_revision в records.json.",
    }
    (args.output / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
        newline="\n",
    )
    print(f"pack v{version}: {len(documents)} documents, {len(articles)} articles -> {pack_path}")
    print(f"manifest sha256={pack_sha}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
