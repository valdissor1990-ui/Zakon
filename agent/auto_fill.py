#!/usr/bin/env python3
"""Fully automatic fill pipeline for official Minjust-captured texts.

Steps:
  1. Capture sources listed in content/intake/source-requests.json (HTTPS allowlist)
  2. Sync capture metadata
  3. Extract DOCX/RTF → content/extracted/*.txt
  4. Auto-build article-index for each extracted consolidated text
  5. Merge into content/records/records.json (single-source, auto-approved)
  6. Optionally build draft SQLite

Never invents legal text. Uses only bytes captured from official URLs.
pravo.gov.ru requires PROXY_LIST / --proxy-file (Russian exits); without proxies
only Minjust sources that respond from the runner network are filled.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import socket
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
INTAKE = ROOT / "content" / "intake" / "source-requests.json"
EXTRACTED = ROOT / "content" / "extracted"
RECORDS = ROOT / "content" / "records" / "records.json"
EVIDENCE = ROOT / "content" / "evidence"

# Map source_key → document metadata for auto records.
def _document(record_id: str, title: str, number: str, adopted_at: str,
              document_type: str = "code", **dates) -> dict:
    return {
        "id": record_id,
        "title": title,
        "document_type": document_type,
        "number": number,
        "adopted_at": adopted_at,
        "published_at": dates.get("published_at"),
        "effective_from": dates.get("effective_from"),
        "source_revision": "per Minjust API capture",
    }


DOCUMENT_MAP = {
    "api_gk_part_1": _document("ru-civil-code-part-1", "Гражданский кодекс Российской Федерации. Часть первая", "51-ФЗ", "1994-11-30"),
    "api_gk_part_2": _document("ru-civil-code-part-2", "Гражданский кодекс Российской Федерации. Часть вторая", "14-ФЗ", "1996-01-26"),
    "api_gk_part_3": _document("ru-civil-code-part-3", "Гражданский кодекс Российской Федерации. Часть третья", "146-ФЗ", "2001-11-26"),
    "api_gk_part_4": _document("ru-civil-code-part-4", "Гражданский кодекс Российской Федерации. Часть четвертая", "230-ФЗ", "2006-12-18"),
    "api_uk": _document("ru-criminal-code", "Уголовный кодекс Российской Федерации", "63-ФЗ", "1996-06-13",
                        published_at="1996-06-18", effective_from="1997-01-01"),
    "api_upk": _document("ru-criminal-procedure-code", "Уголовно-процессуальный кодекс Российской Федерации", "174-ФЗ", "2001-12-18"),
    "api_gpk": _document("ru-civil-procedure-code", "Гражданский процессуальный кодекс Российской Федерации", "138-ФЗ", "2002-11-14",
                         published_at="2002-11-20", effective_from="2003-02-01"),
    "api_apk": _document("ru-arbitration-procedure-code", "Арбитражный процессуальный кодекс Российской Федерации", "95-ФЗ", "2002-07-24"),
    "api_koap": _document("ru-administrative-offences-code", "Кодекс Российской Федерации об административных правонарушениях", "195-ФЗ", "2001-12-30",
                          published_at="2002-01-07", effective_from="2002-07-01"),
    "api_tk": _document("ru-labour-code", "Трудовой кодекс Российской Федерации", "197-ФЗ", "2001-12-30"),
    "api_sk": _document("ru-family-code", "Семейный кодекс Российской Федерации", "223-ФЗ", "1995-12-29"),
    "api_zhk": _document("ru-housing-code", "Жилищный кодекс Российской Федерации", "188-ФЗ", "2004-12-29"),
    "api_zk": _document("ru-land-code", "Земельный кодекс Российской Федерации", "136-ФЗ", "2001-10-25"),
    "api_grk": _document("ru-urban-planning-code", "Градостроительный кодекс Российской Федерации", "190-ФЗ", "2004-12-29"),
    "api_nk_part_1": _document("ru-tax-code-part-1", "Налоговый кодекс Российской Федерации. Часть первая", "146-ФЗ", "1998-07-31"),
    "api_nk_part_2": _document("ru-tax-code-part-2", "Налоговый кодекс Российской Федерации. Часть вторая", "117-ФЗ", "2000-08-05"),
    "api_bk": _document("ru-budget-code", "Бюджетный кодекс Российской Федерации", "145-ФЗ", "1998-07-31"),
    "api_vk": _document("ru-water-code", "Водный кодекс Российской Федерации", "74-ФЗ", "2006-06-03"),
    "api_lk": _document("ru-forest-code", "Лесной кодекс Российской Федерации", "200-ФЗ", "2006-12-04"),
    "api_air": _document("ru-air-code", "Воздушный кодекс Российской Федерации", "60-ФЗ", "1997-03-19"),
    "api_ktm": _document("ru-merchant-shipping-code", "Кодекс торгового мореплавания Российской Федерации", "81-ФЗ", "1999-04-30"),
    "api_kas": _document("ru-code-of-administrative-judicial-procedure", "Кодекс административного судопроизводства Российской Федерации", "21-ФЗ", "2015-03-08",
                         published_at="2015-03-09", effective_from="2015-09-15"),
    "api_uik": _document("ru-penal-execution-code", "Уголовно-исполнительный кодекс Российской Федерации", "1-ФЗ", "1996-12-18"),
    "api_adv": _document("ru-advocacy-law", "Федеральный закон от 31.05.2002 № 63-ФЗ «Об адвокатской деятельности и адвокатуре в Российской Федерации»", "63-ФЗ", "2002-05-31",
                         document_type="federal_law", published_at="2002-06-05", effective_from="2002-07-01"),
    "api_freeaid": _document("ru-free-legal-aid-law", "Федеральный закон от 21.11.2011 № 324-ФЗ «О бесплатной юридической помощи в Российской Федерации»", "324-ФЗ", "2011-11-21",
                             document_type="federal_law"),
    "constitution_minjust_rtf": _document("ru-constitution", "Конституция Российской Федерации", "", "1993-12-12",
                                          document_type="constitution", published_at="1993-12-25",
                                          effective_from="1993-12-25"),
}


def run(cmd: list[str], check: bool = True) -> subprocess.CompletedProcess:
    print("+", " ".join(cmd), flush=True)
    return subprocess.run(cmd, cwd=ROOT, check=check)


def sha256_text(s: str) -> str:
    return hashlib.sha256(s.encode("utf-8")).hexdigest()


def load_intake() -> dict:
    return json.loads(INTAKE.read_text(encoding="utf-8"))


def host_reachable(host: str, timeout: float = 10.0) -> bool:
    try:
        with socket.create_connection((host, 443), timeout=timeout):
            return True
    except OSError:
        return False


def step_capture(proxy_file: str | None) -> None:
    # API sources need POST + the exact document_text_tag field; GET sources
    # (Constitution RTF) still go through capture_sources. A proxy can reach the
    # API from a non-Russian network, so do not gate capture on the direct probe.
    api_ready = host_reachable("pravo-search.minjust.ru")
    if api_ready or proxy_file:
        cmd = [
            sys.executable,
            "agent/capture_minjust_search.py",
            "--intake", str(INTAKE),
            "--evidence", str(EVIDENCE),
            "--extracted", str(EXTRACTED),
        ]
        if proxy_file:
            cmd.extend(["--proxy-file", proxy_file])
        result = run(cmd, check=False)
        # Exit code 2 means the portal certificate no longer matches the pin.
        # Silently keeping old evidence would stop updates without any signal.
        if result.returncode == 2:
            raise SystemExit(
                "Minjust certificate pin mismatch: verify the new certificate "
                "and update PINNED_CERT_SHA256 in agent/capture_minjust_search.py"
            )
    else:
        print("SKIP API capture: pravo-search.minjust.ru unreachable; keeping evidence", flush=True)
    # The portal is the geo-block signal; a proxy can still reach other hosts.
    if not proxy_file and not api_ready:
        print("SKIP HTTP capture: Minjust portal unreachable; keeping evidence", flush=True)
        return
    # capture_sources expects a JSON with sources[]; intake has that shape
    cmd = [
        sys.executable,
        "agent/capture_sources.py",
        "--records",
        str(INTAKE),
        "--output",
        str(EVIDENCE),
    ]
    if proxy_file:
        cmd.extend(["--proxy-file", proxy_file])
    # Do not fail the whole pipeline if some sources (pravo) fail
    run(cmd, check=False)
    report = EVIDENCE / "capture-report.json"
    if report.is_file():
        run([
            sys.executable,
            "agent/sync_capture_metadata.py",
            "--records",
            str(INTAKE),
            "--report",
            str(report),
            "--evidence",
            str(EVIDENCE),
        ], check=False)


def step_extract() -> None:
    run([sys.executable, "agent/extract_source_text.py"], check=False)


def step_index() -> list[str]:
    intake = load_intake()
    indexed: list[str] = []
    for source in intake.get("sources", []):
        key = source.get("key")
        if key not in DOCUMENT_MAP:
            continue
        if source.get("capture_status") != "captured":
            continue
        if not source.get("legal_text_extraction_performed"):
            continue
        text_name = source.get("extracted_candidate_file")
        if not text_name:
            continue
        text_path = EXTRACTED / text_name
        if not text_path.is_file():
            continue
        meta = DOCUMENT_MAP[key]
        out = EXTRACTED / f"{key}.article-index.json"
        cmd = [
            sys.executable,
            "agent/auto_index_articles.py",
            "--text", str(text_path),
            "--document-id", meta["id"],
            "--document-title", meta["title"],
            "--source-key", key,
            "--official-url", source["official_url"],
            "--sha256", source["sha256"],
            "--retrieved-at", source.get("retrieved_at") or "",
            "--byte-length", str(source.get("byte_length") or 0),
            "--registry-id", source.get("registry_id", "minjust_official_documents"),
            "--output", str(out),
        ]
        try:
            run(cmd)
            indexed.append(key)
        except subprocess.CalledProcessError as err:
            print(f"INDEX SKIP {key}: {err}", flush=True)
    return indexed


def build_document_from_index(index_path: Path, text_path: Path, meta: dict, source: dict) -> dict:
    idx = json.loads(index_path.read_text(encoding="utf-8"))
    text = text_path.read_text(encoding="utf-8")
    articles = []
    used_ids: set[str] = set()
    for a in idx["articles"]:
        body = text[a["start_char"]:a["end_char"]].strip()
        if not body:
            raise ValueError(f"Empty body for article {a.get('number')} in {meta['id']}")
        article_id = f"{meta['id']}-art-{str(a['number']).replace('.', '-')}"
        if article_id in used_ids:
            # Repeated KoAP headings keep ordinal suffix so SQLite ids stay unique.
            article_id = f"{article_id}-{a['ordinal']}"
        used_ids.add(article_id)
        articles.append({
            "id": article_id,
            "ordinal": a["ordinal"],
            "number": a["number"],
            "title": a.get("heading") or "",
            "body": body,
            "parent_id": None,
            "effective_from": None,
            "effective_to": None,
        })
    bodies = "\n".join(f"{x['title']}\n{x['body']}" for x in articles)
    text_sha = sha256_text(bodies)
    now = datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")
    return {
        "id": meta["id"],
        "title": meta["title"],
        "document_type": meta["document_type"],
        "number": meta.get("number", ""),
        "adopted_at": meta.get("adopted_at"),
        "published_at": meta.get("published_at"),
        "effective_from": meta.get("effective_from"),
        "effective_to": None,
        "legal_status": "in_force",
        "jurisdiction": "RU",
        "primary_source_key": source["key"],
        "source_revision": source.get("document_edition") or meta.get("source_revision", "per capture"),
        "verified_at": now[:10],
        "verification_status": "single_source",
        "text_sha256": text_sha,
        "source_checks": [{
            "source_key": source["key"],
            "status": "match",
            "retrieved_at": source.get("retrieved_at") or now,
            "source_document_id": meta["id"],
            "sha256": source["sha256"],
            "comparison_notes": (
                "Auto-filled from single official Minjust capture "
                "(single-source policy). Revision currency not independently verified."
            ),
        }],
        "articles": articles,
        "cross_references": [],
        "status_history": [],
    }


def step_records(indexed_keys: list[str]) -> int:
    intake = load_intake()
    sources_by_key = {s["key"]: s for s in intake.get("sources", [])}
    existing = {"release": {}, "sources": [], "documents": []}
    if RECORDS.is_file():
        try:
            existing = json.loads(RECORDS.read_text(encoding="utf-8"))
        except json.JSONDecodeError:
            pass

    docs_by_id = {d["id"]: d for d in existing.get("documents", []) if isinstance(d, dict)}
    sources_out = {s["key"]: s for s in existing.get("sources", []) if isinstance(s, dict) and "key" in s}

    for key in indexed_keys:
        source = sources_by_key.get(key)
        if not source:
            continue
        meta = DOCUMENT_MAP[key]
        index_path = EXTRACTED / f"{key}.article-index.json"
        text_path = EXTRACTED / source["extracted_candidate_file"]
        if not index_path.is_file() or not text_path.is_file():
            continue
        doc = build_document_from_index(index_path, text_path, meta, source)
        old_doc = docs_by_id.get(doc["id"])
        if (
            old_doc
            and old_doc.get("text_sha256") == doc["text_sha256"]
            and old_doc.get("verification_status") == doc["verification_status"]
            and old_doc.get("source_checks") == doc["source_checks"]
        ):
            # Keep verified_at/source_checks so unchanged content stays byte-identical
            # and the daily workflow does not commit a 21 MB records.json rewrite.
            doc = old_doc
        docs_by_id[doc["id"]] = doc
        sources_out[key] = {
            "key": key,
            "registry_id": source.get("registry_id", "minjust_official_documents"),
            "name": source.get("name") or f"Minjust {key}",
            "publisher": source.get("publisher") or "Министерство юстиции Российской Федерации",
            "official_url": source["official_url"],
            "source_type": source.get("source_type", "official_consolidated_text"),
            "retrieved_at": source.get("retrieved_at"),
            "source_document_id": meta["id"],
            "sha256": source["sha256"],
            "notes": "Auto-captured official original; used under single-source policy",
        }
        for field in ("evidence_mode", "raw_response_sha256"):
            if source.get(field):
                sources_out[key][field] = source[field]

    now = datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")
    documents = list(docs_by_id.values())
    previous_release = existing.get("release", {})
    content_digest = hashlib.sha256(
        json.dumps(documents, ensure_ascii=False, sort_keys=True).encode("utf-8")
    ).hexdigest()
    previous_digest = hashlib.sha256(
        json.dumps(existing.get("documents", []), ensure_ascii=False, sort_keys=True).encode("utf-8")
    ).hexdigest()
    content_changed = content_digest != previous_digest
    previous_code = int(previous_release.get("version_code") or 8)
    # A new content release must get a higher version_code for the app update
    # check, manifest validation and delta generation to accept it.
    version_code = previous_code + 1 if (content_changed and previous_release) else previous_code
    content_version = (
        f"0.2.{version_code}-auto"
        if content_changed and previous_release
        else (previous_release.get("version") or "0.2.0-auto")
    )
    records = {
        "release": {
            "version": content_version,
            "version_code": version_code,
            "created_at": now if content_changed or not previous_release else previous_release.get("created_at", now),
            "effective_as_of": (
                now[:10] if content_changed or not previous_release
                else previous_release.get("effective_as_of", now[:10])
            ),
            "notes": (
                "Auto-filled from the official Minjust NPA search portal "
                "(single-source policy); no cross-check is claimed."
            ),
        },
        "sources": list(sources_out.values()),
        "documents": documents,
    }
    RECORDS.parent.mkdir(parents=True, exist_ok=True)
    # Write atomically: a killed process must not leave a truncated records.json
    # that the next run would treat as "no documents" and publish a tiny pack.
    temporary = RECORDS.with_suffix(".json.tmp")
    temporary.write_text(json.dumps(records, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    temporary.replace(RECORDS)
    print(f"records.json: {len(documents)} document(s), {len(sources_out)} source(s)")
    return len(documents)


def step_pack() -> None:
    command = [
        sys.executable,
        "agent/build_pack_from_records.py",
        "--records", str(RECORDS),
    ]
    # Without the previous pack the regression guard has nothing to compare
    # with and never runs.
    previous_pack = ROOT / "content" / "updates" / "pack.json"
    if previous_pack.is_file():
        command.extend(["--previous-pack", str(previous_pack)])
    # Exit code 3 means "content unchanged", not a failure.
    result = run(command, check=False)
    if result.returncode not in (0, 3):
        raise SystemExit(f"Pack build failed with exit code {result.returncode}")


def step_database() -> None:
    if not RECORDS.is_file():
        print("No records.json — skip database")
        return
    run([
        sys.executable,
        "agent/build_database.py",
        "--records", str(RECORDS),
        "--output", str(ROOT / "dist" / "content"),
    ], check=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--proxy-file", default=None)
    parser.add_argument("--skip-capture", action="store_true")
    parser.add_argument("--skip-database", action="store_true")
    args = parser.parse_args()

    if not args.skip_capture:
        step_capture(args.proxy_file)
    step_extract()
    indexed = step_index()
    n = step_records(indexed)
    if n > 0:
        step_pack()
    if not args.skip_database and n > 0:
        step_database()
    print(f"AUTO-FILL DONE: indexed={len(indexed)}, documents_in_records={n}")
    return 0 if n > 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
