#!/usr/bin/env python3
"""Capture consolidated legal texts from the official Minjust NPA search API.

The portal certificate expired on 2026-03-28 and the server does not send the
intermediate, so normal CA validation cannot pass. Instead of accepting any
certificate, the connection is pinned to the portal's leaf SHA-256: a MITM
cannot complete a TLS handshake without the matching private key. When the
portal renews its certificate the capture fails with a pin mismatch; verify
the new certificate and update ``PINNED_CERT_SHA256`` explicitly.

The saved evidence is the exact ``document_text_tag`` field, not a rewritten
text; the raw API response hash is recorded separately. Extraction only
converts HTML markup to plain text.
"""
from __future__ import annotations

import argparse
import hashlib
import http.client
import json
import re
import socket
import ssl
import time
from datetime import datetime, timezone
from pathlib import Path

from minjust_text import html_field_to_text

ROOT = Path(__file__).resolve().parents[1]
INTAKE = ROOT / "content" / "intake" / "source-requests.json"
EVIDENCE = ROOT / "content" / "evidence"
EXTRACTED = ROOT / "content" / "extracted"
API_HOST = "pravo-search.minjust.ru"
API_PATH = "/bigs/showDocument.action"
API_URL = f"https://{API_HOST}{API_PATH}"
PINNED_CERT_SHA256 = "3f773e02457d5f26fc704488f4735e3bc39e5c53e500f76ff20dccea9955fe76"
EVIDENCE_MODE = "official_field_copy_no_rewrite"
ARTICLE_RE = re.compile(r"(?m)^[ \t]*Статья[ \t]+[0-9]")


class PinMismatch(RuntimeError):
    """The portal presented a certificate that is not the pinned one."""


def _post(payload: bytes, timeout: int) -> bytes:
    context = ssl.create_default_context()
    context.check_hostname = False
    context.verify_mode = ssl.CERT_NONE
    connection = http.client.HTTPSConnection(API_HOST, 443, timeout=timeout, context=context)
    try:
        connection.connect()
        der = connection.sock.getpeercert(binary_form=True)
        actual = hashlib.sha256(der).hexdigest()
        if actual != PINNED_CERT_SHA256:
            raise PinMismatch(
                f"Minjust certificate pin mismatch: {actual}. "
                "Verify the new certificate and update PINNED_CERT_SHA256."
            )
        connection.request(
            "POST",
            API_PATH,
            body=payload,
            headers={
                "Content-Type": "application/json; charset=utf-8",
                "Accept": "application/json",
            },
        )
        response = connection.getresponse()
        body = response.read()
        if response.status >= 400:
            raise RuntimeError(f"Minjust API HTTP {response.status}")
        return body
    finally:
        connection.close()


def _now() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def _extract_fields(document: dict) -> dict:
    fields: dict = {}
    for field in document.get("fields", []):
        fields.setdefault(field.get("name"), field.get("value"))
    return fields


def capture(source: dict, evidence_dir: Path, extracted_dir: Path, timeout: int) -> dict:
    document_id = source["api_document_id"]
    groups = source.get("api_groups") or ["Текущие редакции"]
    shard = source.get("api_shard") or groups[0]
    request = {
        "request": {"groups": groups, "id": document_id, "shard": shard},
        "saveBoostQuery": False,
    }
    payload = json.dumps(request, ensure_ascii=False).encode("utf-8")
    last_error: Exception | None = None
    raw = b""
    for attempt in range(3):
        try:
            raw = _post(payload, timeout)
            break
        except PinMismatch:
            # Retrying cannot fix a changed certificate; fail fast instead of
            # spending 12 seconds per document on an identical error.
            raise
        except Exception as error:  # network errors must not discard existing evidence
            last_error = error
            print(f"RETRY {source['key']} {attempt + 1}/3: {type(error).__name__}: {error}", flush=True)
            time.sleep(4)
    else:
        raise RuntimeError(f"{type(last_error).__name__}: {last_error}")

    document = json.loads(raw).get("document")
    if not document:
        raise RuntimeError("API response has no document")
    fields = _extract_fields(document)
    tag = fields.get("document_text_tag") or ""
    if not tag:
        raise RuntimeError("API document has no document_text_tag")

    tag_bytes = tag.encode("utf-8")
    digest = hashlib.sha256(tag_bytes).hexdigest()
    raw_digest = hashlib.sha256(raw).hexdigest()
    directory = evidence_dir / source["key"]
    directory.mkdir(parents=True, exist_ok=True)
    filename = f"{digest}.source"
    metadata_path = directory / f"{digest}.json"

    previous_sha = source.get("sha256")
    previous_retrieved = source.get("retrieved_at")
    if metadata_path.is_file():
        previous_metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
        if previous_metadata.get("sha256", "").lower() == digest:
            previous_retrieved = previous_metadata.get("retrieved_at") or previous_retrieved
    retrieved_at = previous_retrieved if previous_sha == digest and previous_retrieved else _now()
    if not (directory / filename).is_file():
        (directory / filename).write_bytes(tag_bytes)

    text = html_field_to_text(tag)
    extracted_dir.mkdir(parents=True, exist_ok=True)
    text_name = f"{source['key']}.txt"
    text_path = extracted_dir / text_name
    text_hash = hashlib.sha256(text.encode("utf-8")).hexdigest()
    if not text_path.is_file() or hashlib.sha256(text_path.read_bytes()).hexdigest() != text_hash:
        text_path.write_text(text, encoding="utf-8", newline="\n")

    metadata = {
        "source_key": source["key"],
        "registry_id": source["registry_id"],
        "requested_url": source.get("official_url", API_URL),
        "final_url": API_URL,
        "retrieved_at": retrieved_at,
        "content_type": "text/html; charset=utf-8",
        "byte_length": len(tag_bytes),
        "sha256": digest,
        "evidence_file": filename,
        "legal_text_extraction_performed": False,
        "evidence_mode": EVIDENCE_MODE,
        "raw_response_sha256": raw_digest,
        "raw_response_bytes": len(raw),
        "document_id": document_id,
        "document_name": fields.get("document_name"),
        "document_number": fields.get("document_number"),
        "document_edition": fields.get("document_edition"),
        "document_state": fields.get("document_state"),
        "document_registration": fields.get("document_registration"),
    }
    if not metadata_path.is_file():
        metadata_path.write_text(json.dumps(metadata, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    source.update({
        "capture_status": "captured",
        "sha256": digest,
        "retrieved_at": retrieved_at,
        "final_url": API_URL,
        "content_type": metadata["content_type"],
        "byte_length": len(tag_bytes),
        "evidence_file": filename,
        "evidence_mode": EVIDENCE_MODE,
        "raw_response_sha256": raw_digest,
        "raw_response_bytes": len(raw),
        "document_name": metadata["document_name"],
        "document_number": metadata["document_number"],
        "document_edition": metadata["document_edition"],
        "document_state": metadata["document_state"],
        "document_registration": metadata["document_registration"],
        "legal_text_extraction_performed": True,
        "extracted_candidate_file": text_name,
        "extracted_candidate_sha256": text_hash,
        "article_heading_candidates": len(ARTICLE_RE.findall(text)),
    })
    source.pop("capture_error", None)
    return {
        "source_key": source["key"],
        "sha256": digest,
        "text_sha256": text_hash,
        "document_edition": metadata["document_edition"],
        "changed": previous_sha != digest,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--intake", type=Path, default=INTAKE)
    parser.add_argument("--evidence", type=Path, default=EVIDENCE)
    parser.add_argument("--extracted", type=Path, default=EXTRACTED)
    parser.add_argument("--only", default="", help="Comma-separated source keys")
    parser.add_argument("--timeout", type=int, default=300)
    args = parser.parse_args()

    data = json.loads(args.intake.read_text(encoding="utf-8"))
    only = {key.strip() for key in args.only.split(",") if key.strip()}
    sources = [
        source for source in data.get("sources", [])
        if source.get("capture_adapter") == "minjust_search_api"
        and (not only or source.get("key") in only)
    ]
    if not sources:
        print("No Minjust API sources selected.")
        return 0

    # The portal is unreachable from non-Russian networks; without this probe
    # the CI job would spend 10+ minutes per document on timeouts.
    try:
        with socket.create_connection(("pravo-search.minjust.ru", 443), timeout=10):
            pass
    except OSError as error:
        print(f"SKIP: pravo-search.minjust.ru unreachable ({error}); keeping existing evidence.")
        return 0

    results, failures = [], []
    for source in sources:
        print(f"Capturing {source['key']} ({source.get('api_document_id')})", flush=True)
        try:
            result = capture(source, args.evidence, args.extracted, args.timeout)
            results.append(result)
            state = "changed" if result["changed"] else "unchanged"
            print(f"OK {source['key']}: {result['document_edition']} ({state})", flush=True)
        except PinMismatch as error:
            # Every remaining source would fail identically; surface it loudly.
            print(f"ABORT: {error}", flush=True)
            return 2
        except Exception as error:
            failures.append({"source_key": source["key"], "error": f"{type(error).__name__}: {error}"})
            if source.get("capture_status") == "captured":
                source["last_capture_error"] = f"{type(error).__name__}: {error}"
            else:
                source["capture_status"] = "failed"
                source["capture_error"] = f"{type(error).__name__}: {error}"
            print(f"FAILED {source['key']}: {type(error).__name__}: {error}", flush=True)

    args.intake.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    report = {
        "status": "captured" if results else "failed",
        "evidence_mode": EVIDENCE_MODE,
        "sources": results,
        "failures": failures,
    }
    report_path = args.evidence / "minjust-search-report.json"
    report_path.parent.mkdir(parents=True, exist_ok=True)
    report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Minjust API: {len(results)} captured, {len(failures)} failed.")
    return 0 if results or not failures else 1


if __name__ == "__main__":
    raise SystemExit(main())
