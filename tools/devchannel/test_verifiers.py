"""Standalone checks of the release verifiers (no other file of tools/devchannel needed): every shared vector gets the
same verdict from verify_release.py (with the `cryptography` Ed25519 when installed and with the built-in one) and from the
browser verifier under node (WebCrypto and the pure-JS Ed25519 fallback).

    python -X utf8 tools/devchannel/test_verifiers.py
"""
import base64
import json
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import verify_release as vr  # noqa: E402

VECTORS = json.loads((HERE / "test-vectors" / "devchannel.json").read_text(encoding="utf-8"))
NODE = shutil.which("node")


def run_py(c, use_lib):
    return vr.verify(c["manifest"].encode(), c["sig"], c["proof"].encode(), VECTORS["pins"], now=c["now"], jar=base64.b64decode(c["jar_b64"]),
                     uuid=c["player_uuid"], mc=c["mc"], loader=c["loader_version"], last_seq=c["last_seq"], use_lib=use_lib)["kind"]


def run_js(cases, pins, mode):
    with tempfile.TemporaryDirectory() as t:
        f = Path(t) / "cases.json"
        f.write_text(json.dumps({"cases": cases, "pins": pins}), encoding="utf-8")
        r = subprocess.run([NODE, str(HERE / "test-verify-release.cjs"), str(f), mode], capture_output=True, text=True)
        assert r.returncode == 0, r.stderr
        return json.loads(r.stdout)


class Vectors(unittest.TestCase):
    def test_python_verifier_gives_the_expected_verdict_with_each_ed25519_backend(self):
        for use_lib in (True, False):
            for c in VECTORS["cases"]:
                with self.subTest(c["name"], lib=use_lib):
                    self.assertEqual(run_py(c, use_lib), c["expect"])

    @unittest.skipUnless(NODE, "node is not installed")
    def test_browser_verifier_gives_the_expected_verdict_with_webcrypto_and_the_js_fallback(self):
        for mode in ("webcrypto", "js"):
            got = run_js(VECTORS["cases"], VECTORS["pins"], mode)
            for c in VECTORS["cases"]:
                with self.subTest(c["name"], mode=mode):
                    self.assertEqual(got[c["name"]], c["expect"])


if __name__ == "__main__":
    unittest.main()
