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
import os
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
    "ru-civil-code-part-1": "gk",
    "ru-civil-code-part-2": "gk",
    "ru-civil-code-part-3": "gk",
    "ru-civil-code-part-4": "gk",
    "ru-criminal-code": "uk",
    "ru-criminal-procedure-code": "upk",
    "ru-civil-procedure-code": "gpk",
    "ru-arbitration-procedure-code": "apk",
    "ru-administrative-offences-code": "koap",
    "ru-labour-code": "tk",
    "ru-family-code": "sk",
    "ru-housing-code": "zhk",
    "ru-land-code": "zk",
    "ru-urban-planning-code": "grk",
    "ru-tax-code-part-1": "nk",
    "ru-tax-code-part-2": "nk",
    "ru-budget-code": "bk",
    "ru-water-code": "vk",
    "ru-forest-code": "lk",
    "ru-air-code": "air",
    "ru-merchant-shipping-code": "ktm",
    "ru-code-of-administrative-judicial-procedure": "kas",
    "ru-penal-execution-code": "uik",
    "ru-advocacy-law": "adv",
    "ru-free-legal-aid-law": "freeaid",
}

APP_ORDER = [
    "gk", "uk", "upk", "gpk", "apk", "koap", "tk", "sk", "zhk", "zk",
    "grk", "nk", "bk", "vk", "lk", "air", "ktm", "kas", "uik",
    "const", "adv", "freeaid",
]

MULTI_PART = {
    "gk": {
        "title": "Гражданский кодекс Российской Федерации",
        "number": "51-ФЗ, 14-ФЗ, 146-ФЗ, 230-ФЗ",
        "records": [
            "ru-civil-code-part-1", "ru-civil-code-part-2",
            "ru-civil-code-part-3", "ru-civil-code-part-4",
        ],
    },
    "nk": {
        "title": "Налоговый кодекс Российской Федерации",
        "number": "146-ФЗ, 117-ФЗ",
        "records": ["ru-tax-code-part-1", "ru-tax-code-part-2"],
    },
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
    by_id = {doc["id"]: doc for doc in data.get("documents", [])}
    groups: dict[str, list[dict]] = {}
    for doc in data.get("documents", []):
        groups.setdefault(APP_DOCUMENT_IDS.get(doc["id"], doc["id"]), []).append(doc)

    app_ids = [app for app in APP_ORDER if app in groups]
    app_ids += sorted(app for app in groups if app not in APP_ORDER)

    documents = []
    articles = []
    for app_id in app_ids:
        group = groups[app_id]
        if app_id in MULTI_PART:
            parts = MULTI_PART[app_id]
            group = [by_id[record] for record in parts["records"] if record in by_id]
            title = parts["title"]
            number = parts["number"]
        else:
            title = group[0].get("title", "")
            number = group[0].get("number", "")
        if not group:
            continue
        documents.append({
            "id": app_id,
            "title": title,
            "document_type": group[0].get("document_type", "code"),
            "number": number,
            "legal_status": PACK_LEGAL_STATUS,
            "verification_status": PACK_VERIFICATION_STATUS,
        })
        used: set[str] = set()
        ordinal = 0
        for doc in group:
            for article in sorted(doc.get("articles", []), key=lambda a: int(a["ordinal"])):
                body = article.get("body", "").strip()
                if not body:
                    raise ValueError(f"{doc['id']} article {article.get('number')}: empty body")
                ordinal += 1
                articles.append({
                    "id": article_id(app_id, str(article["number"]), used),
                    "document_id": app_id,
                    "ordinal": ordinal,
                    "number": str(article["number"]),
                    "title": article.get("title") or "",
                    "body": body,
                })

    unchanged = False
    if previous_pack and previous_pack.is_file():
        previous = json.loads(previous_pack.read_text(encoding="utf-8"))
        previous_documents = len(previous.get("documents") or [])
        previous_articles = len(previous.get("articles") or [])
        # Publishing a shrunken pack silently removes norms from every client.
        # A real removal (a document left the current-editions shard) needs an
        # explicit ZAKON_ALLOW_PACK_SHRINK=1, otherwise the daily run would stay
        # blocked and the app would never get updates again.
        shrink_allowed = os.environ.get("ZAKON_ALLOW_PACK_SHRINK") == "1"
        if previous_documents and len(documents) < previous_documents and not shrink_allowed:
            raise SystemExit(
                "Refusing to publish: document count dropped "
                f"from {previous_documents} to {len(documents)} "
                "(set ZAKON_ALLOW_PACK_SHRINK=1 if this is intended)"
            )
        if previous_articles and len(articles) < int(previous_articles * 0.98) and not shrink_allowed:
            raise SystemExit(
                "Refusing to publish: article count dropped "
                f"from {previous_articles} to {len(articles)} "
                "(set ZAKON_ALLOW_PACK_SHRINK=1 if this is intended)"
            )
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
