"""Standalone checks of the release verifiers (no other file of tools/devchannel needed): every shared vector gets the
same verdict from verify_release.py (with the `cryptography` Ed25519 when installed and with the built-in one) and from the
browser verifier under node (WebCrypto and the pure-JS Ed25519 fallback).

    python -X utf8 tools/devchannel/test_verifiers.py
"""
import base64
import hashlib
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
NATIVES = json.loads((HERE / "test-vectors" / "devchannel-natives.json").read_text(encoding="utf-8"))
NODE = shutil.which("node")


def natives_of(c):
    nb = c.get("natives_b64")
    return None if nb is None else {p: (None if b is None else base64.b64decode(b)) for p, b in nb.items()}


def run_py(c, use_lib, pins=None):
    return vr.verify(c["manifest"].encode(), c["sig"], c["proof"].encode(), pins or VECTORS["pins"], now=c["now"], jar=base64.b64decode(c["jar_b64"]),
                     uuid=c["player_uuid"], mc=c["mc"], loader=c["loader_version"], last_seq=c["last_seq"], use_lib=use_lib,
                     natives_files=natives_of(c))["kind"]


def run_js(cases, pins, mode, loaders=None):
    with tempfile.TemporaryDirectory() as t:
        f = Path(t) / "cases.json"
        f.write_text(json.dumps({"cases": cases, "pins": pins, "loaders": loaders}), encoding="utf-8")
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
                    self.assertEqual(got[c["name"]]["kind"], c["expect"])


class NativesVectors(unittest.TestCase):
    """Releases with `natives`: valid, a wrong hash or size, a missing file, an extra platform key, a missing abi, a loader floor below 0.3.0."""

    def test_both_verifiers_agree_on_every_natives_case(self):
        cases = NATIVES["cases"]
        self.assertEqual({c["expect"] for c in cases}, {"ok", "natives", "manifest"})
        for use_lib in (True, False):
            for c in cases:
                with self.subTest(c["name"], lib=use_lib):
                    self.assertEqual(run_py(c, use_lib, NATIVES["pins"]), c["expect"])
        if NODE:
            for mode in ("webcrypto", "js"):
                got = run_js(cases, NATIVES["pins"], mode)
                for c in cases:
                    with self.subTest(c["name"], mode=mode):
                        self.assertEqual(got[c["name"]]["kind"], c["expect"])

    def test_dropped_native_file_is_matched_to_its_platform_entry(self):
        c = next(x for x in NATIVES["cases"] if x["name"] == "ok_natives")
        m = json.loads(c["manifest"])
        files = natives_of(c)
        self.assertIn("linux-x86_64", vr.match_native_file(m, files["linux-x86_64"]))
        with self.assertRaises(vr.Refused):
            vr.match_native_file(m, files["linux-x86_64"] + b"x")
        with self.assertRaises(vr.Refused):
            vr.match_native_file({}, b"x")
        if NODE:
            for name, blob, want in (("hit", files["macos-aarch64"], "PASS"), ("miss", b"not it", "FAIL")):
                d = dict(c, name=name, native_file_b64=base64.b64encode(blob).decode())
                with self.subTest(name):
                    self.assertEqual(run_js([d], NATIVES["pins"], "webcrypto")[name]["steps"]["nativefile"], want)

    def test_a_release_without_natives_passes_the_natives_step_and_an_unfetched_one_is_skipped(self):
        c = VECTORS["cases"][0]
        rep = vr.verify(c["manifest"].encode(), c["sig"], c["proof"].encode(), VECTORS["pins"], now=c["now"], uuid=c["player_uuid"], mc=c["mc"],
                        loader=c["loader_version"], last_seq=c["last_seq"], natives_files={})
        self.assertEqual(next(s["status"] for s in rep["steps"] if s["id"] == "natives"), "PASS")
        n = next(x for x in NATIVES["cases"] if x["name"] == "ok_natives")
        rep = vr.verify(n["manifest"].encode(), n["sig"], n["proof"].encode(), NATIVES["pins"], now=n["now"], uuid=n["player_uuid"], mc=n["mc"],
                        loader=n["loader_version"], last_seq=n["last_seq"])
        self.assertEqual(next(s["status"] for s in rep["steps"] if s["id"] == "natives"), "SKIP")
        self.assertEqual(rep["kind"], "ok")


class LoaderAndSourceChecks(unittest.TestCase):
    """The two optional checks of verify_release.py (the browser page's are compared in test_devchannel.py)."""

    def test_loader_jar_official_unknown_and_too_old(self):
        loaders = [{"version": "0.2.1", "sha256": hashlib.sha256(b"a").hexdigest()}, {"version": "0.2.2", "sha256": hashlib.sha256(b"b").hexdigest()}]
        manifest = {"loader": {"min": "0.2.2"}}
        self.assertIn("0.2.2", vr.check_loader(b"b", loaders, manifest))
        with self.assertRaises(vr.Refused):
            vr.check_loader(b"a", loaders, manifest)
        with self.assertRaises(vr.Refused):
            vr.check_loader(b"zzz", loaders, manifest)

    def test_source_tag_must_name_the_manifest_commit(self):
        commit = "a" * 40
        m = {"module": {"version": "1", "source": {"repo": "https://github.com/hubly12/note-vocal-dev", "commit": commit}}}
        self.assertIn("notevocal-module-1", vr.check_source(m, "1", {"commit": commit}))
        for bad in ({"commit": "b" * 40}, {"missing": True}):
            with self.assertRaises(vr.Refused):
                vr.check_source(m, "1", bad)
        for warn in ({"unreachable": "x"}, None):
            with self.assertRaises(vr.Warned):
                vr.check_source(m, "1", warn)


if __name__ == "__main__":
    unittest.main()
