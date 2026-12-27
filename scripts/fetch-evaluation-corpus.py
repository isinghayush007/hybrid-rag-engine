#!/usr/bin/env python3
"""Fetch and verify the pinned evaluation corpus.

The corpus manifest is data/evaluation/corpus-manifest.json by default. Downloaded third-party
pages stay under the ignored data/ directory and must never be committed. This script is a local
tool: it is intentionally not wired into CI, and non-loopback downloads are refused when CI is set
unless --allow-ci is passed explicitly.
"""

import argparse
import hashlib
import json
import os
import re
import sys
import tempfile
import urllib.request
from pathlib import Path, PurePosixPath
from urllib.parse import urlsplit

SHA256_RE = re.compile(r"^[0-9a-fA-F]{64}$")
LOOPBACK_HOSTS = {"127.0.0.1", "localhost", "::1"}
MANIFEST_FIELDS = {"datasetVersion", "sources"}
SOURCE_FIELDS = {
    "product",
    "productVersion",
    "sourceUrls",
    "retrievalDate",
    "license",
    "reuseTerms",
    "pages",
}
PAGE_FIELDS = {"url", "file", "sha256"}


class ManifestError(Exception):
    pass


def require_object(value, location):
    if not isinstance(value, dict):
        raise ManifestError(f"{location}: expected a JSON object")
    return value


def reject_unknown(value, allowed, location):
    unknown = set(value) - allowed
    if unknown:
        raise ManifestError(f"{location}: unknown field '{sorted(unknown)[0]}'")


def required_text(value, field, location):
    if field not in value:
        raise ManifestError(f"{location}: missing required field '{field}'")
    text = value[field]
    if not isinstance(text, str) or not text.strip():
        raise ManifestError(f"{location}: field '{field}' must be a non-blank string")
    return text


def safe_relative(file, location):
    if not file or file.startswith("/") or "\\" in file or "\x00" in file:
        raise ManifestError(f"{location}: unsafe local filename '{file}'")
    parts = file.split("/")
    if any(part in ("", ".", "..") for part in parts):
        raise ManifestError(f"{location}: unsafe local filename '{file}'")
    relative = PurePosixPath(*parts)
    if str(relative) != file:
        raise ManifestError(f"{location}: local filename must be normalized '{file}'")
    return relative


def require_http_url(url, location):
    try:
        parsed = urlsplit(url)
    except ValueError as error:
        raise ManifestError(f"{location}: invalid URL '{url}': {error}") from error
    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        raise ManifestError(f"{location}: URL must be absolute HTTP(S): '{url}'")


def load_manifest(path):
    try:
        with open(path, encoding="utf-8") as handle:
            root = json.load(handle)
    except (OSError, json.JSONDecodeError) as error:
        raise ManifestError(f"cannot read manifest {path}: {error}") from error
    require_object(root, "manifest")
    reject_unknown(root, MANIFEST_FIELDS, "manifest")
    required_text(root, "datasetVersion", "manifest")
    if "sources" not in root or not isinstance(root["sources"], list) or not root["sources"]:
        raise ManifestError("manifest: field 'sources' must be a non-empty array")

    pages = []
    source_keys = set()
    page_urls = set()
    page_files = set()
    for source_index, source_value in enumerate(root["sources"]):
        location = f"sources[{source_index}]"
        source = require_object(source_value, location)
        reject_unknown(source, SOURCE_FIELDS, location)
        product = required_text(source, "product", location)
        product_version = required_text(source, "productVersion", location)
        source_key = f"{product}@{product_version}"
        if source_key in source_keys:
            raise ManifestError(f"{location}: duplicate source '{source_key}'")
        source_keys.add(source_key)
        source_urls = source.get("sourceUrls")
        if not isinstance(source_urls, list) or not source_urls:
            raise ManifestError(f"{location}: field 'sourceUrls' must be a non-empty array")
        for url in source_urls:
            if not isinstance(url, str) or not url.strip():
                raise ManifestError(f"{location}: sourceUrls must contain non-blank strings")
            require_http_url(url, location)
        required_text(source, "retrievalDate", location)
        required_text(source, "license", location)
        required_text(source, "reuseTerms", location)
        if "pages" not in source or not isinstance(source["pages"], list) or not source["pages"]:
            raise ManifestError(f"{location}: field 'pages' must be a non-empty array")
        for page_index, page_value in enumerate(source["pages"]):
            page_location = f"{location}.pages[{page_index}]"
            page = require_object(page_value, page_location)
            reject_unknown(page, PAGE_FIELDS, page_location)
            url = required_text(page, "url", page_location)
            require_http_url(url, page_location)
            file = required_text(page, "file", page_location)
            relative = safe_relative(file, page_location)
            sha256 = required_text(page, "sha256", page_location)
            if not SHA256_RE.match(sha256):
                raise ManifestError(
                    f"{page_location}: field 'sha256' must be 64 hexadecimal characters"
                )
            if url in page_urls:
                raise ManifestError(f"{page_location}: duplicate page URL '{url}'")
            if file in page_files:
                raise ManifestError(f"{page_location}: duplicate local filename '{file}'")
            page_urls.add(url)
            page_files.add(file)
            pages.append((url, relative, sha256.lower()))
    return root["datasetVersion"], pages


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def is_loopback(url):
    return (urlsplit(url).hostname or "").lower() in LOOPBACK_HOSTS


def download(url, target, expected_sha256, timeout):
    target.parent.mkdir(parents=True, exist_ok=True)
    descriptor, temporary_name = tempfile.mkstemp(
        prefix=".corpus-download-", dir=str(target.parent)
    )
    digest = hashlib.sha256()
    try:
        request = urllib.request.Request(
            url, headers={"User-Agent": "hybrid-rag-evaluation-corpus-fetcher/1.0"}
        )
        with os.fdopen(descriptor, "wb") as output:
            with urllib.request.urlopen(request, timeout=timeout) as response:
                while True:
                    block = response.read(1024 * 1024)
                    if not block:
                        break
                    digest.update(block)
                    output.write(block)
        actual = digest.hexdigest()
        if actual != expected_sha256:
            raise ManifestError(
                f"checksum mismatch for {target}: expected {expected_sha256}, downloaded {actual}"
            )
        os.replace(temporary_name, target)
    except BaseException:
        try:
            os.unlink(temporary_name)
        except FileNotFoundError:
            pass
        raise


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--manifest",
        default="data/evaluation/corpus-manifest.json",
        help="corpus manifest JSON (default: %(default)s)",
    )
    parser.add_argument(
        "--output-dir",
        default="data/evaluation/corpus",
        help="corpus directory (default: %(default)s)",
    )
    parser.add_argument(
        "--verify-only",
        action="store_true",
        help="verify existing files without downloading",
    )
    parser.add_argument(
        "--timeout",
        type=int,
        default=30,
        help="per-request timeout in seconds (default: %(default)s)",
    )
    parser.add_argument(
        "--allow-ci",
        action="store_true",
        help="permit non-loopback downloads when the CI environment variable is set",
    )
    args = parser.parse_args(argv)
    if args.timeout < 1:
        parser.error("--timeout must be positive")

    try:
        _, pages = load_manifest(args.manifest)
    except ManifestError as error:
        print(f"error: {error}", file=sys.stderr)
        return 2

    output_root = Path(args.output_dir)
    ci = os.environ.get("CI", "").strip().lower() not in ("", "0", "false", "no")
    failures = 0
    for url, relative, expected_sha256 in pages:
        target = output_root.joinpath(*relative.parts)
        if args.verify_only:
            if not target.is_file():
                print(f"missing: {relative}", file=sys.stderr)
                failures += 1
            elif sha256_file(target) != expected_sha256:
                print(f"checksum mismatch: {relative}", file=sys.stderr)
                failures += 1
            else:
                print(f"ok: {relative}")
            continue
        if ci and not is_loopback(url) and not args.allow_ci:
            print(
                f"refusing non-loopback download in CI: {url} "
                "(pass --allow-ci only for an intentional local mirror)",
                file=sys.stderr,
            )
            return 2
        try:
            if target.is_file() and sha256_file(target) == expected_sha256:
                print(f"ok: {relative}")
                continue
            download(url, target, expected_sha256, args.timeout)
            print(f"downloaded: {relative}")
        except (OSError, ManifestError) as error:
            print(f"error: {relative}: {error}", file=sys.stderr)
            failures += 1
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())