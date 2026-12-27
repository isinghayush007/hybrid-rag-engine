import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

SCRIPT = Path(__file__).resolve().parents[1] / "fetch-evaluation-corpus.py"


class CorpusHandler(BaseHTTPRequestHandler):
    content = b""

    def do_GET(self):  # noqa: N802 - stdlib handler API
        if self.path != "/guide.html":
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/html")
        self.send_header("Content-Length", str(len(self.content)))
        self.end_headers()
        self.wfile.write(self.content)

    def log_message(self, format, *args):  # noqa: A002 - stdlib handler API
        pass


class FetchEvaluationCorpusTest(unittest.TestCase):
    def setUp(self):
        self.content = b"<html><body><h1>Guide</h1><p>Pinned evidence.</p></body></html>"
        CorpusHandler.content = self.content
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), CorpusHandler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.tempdir = tempfile.TemporaryDirectory()
        self.root = Path(self.tempdir.name)
        self.url = f"http://127.0.0.1:{self.server.server_port}/guide.html"

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=5)
        self.tempdir.cleanup()

    def write_manifest(self, sha256, url=None):
        manifest = {
            "datasetVersion": "test-v1",
            "sources": [
                {
                    "product": "Example",
                    "productVersion": "1.0",
                    "sourceUrls": [url or self.url],
                    "retrievalDate": "2026-12-27",
                    "license": "Apache-2.0",
                    "reuseTerms": "test terms",
                    "pages": [
                        {
                            "url": url or self.url,
                            "file": "docs/guide.html",
                            "sha256": sha256,
                        }
                    ],
                }
            ],
        }
        path = self.root / "corpus-manifest.json"
        path.write_text(json.dumps(manifest), encoding="utf-8")
        return path

    def run_script(self, *args, ci=None):
        env = os.environ.copy()
        if ci is None:
            env.pop("CI", None)
        else:
            env["CI"] = ci
        return subprocess.run(
            [sys.executable, str(SCRIPT), *map(str, args)],
            capture_output=True,
            text=True,
            env=env,
            timeout=30,
            check=False,
        )

    def test_downloads_and_verifies_checksum(self):
        sha256 = hashlib.sha256(self.content).hexdigest()
        manifest = self.write_manifest(sha256)
        output = self.root / "corpus"

        result = self.run_script(
            "--manifest", manifest, "--output-dir", output, ci="true"
        )

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((output / "docs/guide.html").read_bytes(), self.content)

    def test_checksum_failure_leaves_no_file(self):
        manifest = self.write_manifest("0" * 64)
        output = self.root / "corpus"

        result = self.run_script("--manifest", manifest, "--output-dir", output)

        self.assertEqual(result.returncode, 1)
        self.assertIn("checksum mismatch", result.stderr)
        self.assertFalse((output / "docs/guide.html").exists())

    def test_verify_only_detects_missing_and_modified_files(self):
        sha256 = hashlib.sha256(self.content).hexdigest()
        manifest = self.write_manifest(sha256)
        output = self.root / "corpus"
        target = output / "docs/guide.html"
        self.assertEqual(
            self.run_script("--manifest", manifest, "--output-dir", output).returncode, 0
        )

        self.assertEqual(
            self.run_script(
                "--manifest", manifest, "--output-dir", output, "--verify-only"
            ).returncode,
            0,
        )

        target.write_bytes(b"tampered")
        modified = self.run_script(
            "--manifest", manifest, "--output-dir", output, "--verify-only"
        )
        self.assertEqual(modified.returncode, 1)
        self.assertIn("checksum mismatch", modified.stderr)

        target.unlink()
        missing = self.run_script(
            "--manifest", manifest, "--output-dir", output, "--verify-only"
        )
        self.assertEqual(missing.returncode, 1)
        self.assertIn("missing", missing.stderr)

    def test_non_loopback_downloads_are_refused_in_ci(self):
        manifest = self.write_manifest("0" * 64, url="https://example.test/guide.html")

        result = self.run_script(
            "--manifest",
            manifest,
            "--output-dir",
            self.root / "corpus",
            ci="true",
        )

        self.assertEqual(result.returncode, 2)
        self.assertIn("refusing non-loopback download in CI", result.stderr)


if __name__ == "__main__":
    unittest.main()