#!/usr/bin/env python3
"""Verify a NoteVocal dev release the way the dev loader does, from outside the game. Python 3.9+, standard library
only (uses `cryptography` for Ed25519 when it is installed, else a built-in RFC 8032 check, slower but the same answer).

    verify_release.py                                   # fetch https://noteblock.kr/dev/notevocal/ and check it
    verify_release.py --dir ./release                   # manifest.json, manifest.json.sig, manifest.proof.json, the jar
    verify_release.py --jar build/libs/notevocal-module-0.6.0-dev.1.jar    # also: does MY build equal the release?
    verify_release.py --online                          # also: are the pinned audit keys the published ones (DNS TXT, files.noteblock.kr)?
    options: --pins FILE  --uuid UUID  --mc 26.4  --loader 0.2.0  --last-seq N  --now 2026-12-21T09:00:00Z  --json

Steps (stops nothing: every step is reported; the verdict follows the first failed one):
  signature  SSHSIG made by a pinned YubiKey key: namespace notevocal-dev, application ssh:notevocal-dev, touch (and PIN) flags
  proof      the manifest's SHA-256 sits in a signed `devrelease` audit record, in a checkpoint the collector signed and
             rpi1's witness cosigned (docs/devchannel.md, VERIFY.md)
  manifest   schema, channel, validity <= 30 days, not expired, seq, not revoked, module entry; with --uuid/--mc/--loader/--last-seq: the loader's rules
  module     the jar's SHA-256 and size equal the manifest's
  source     (--online) the public repo's tag notevocal-module-<version> names the manifest's module.source.commit (GitHub API)
  loader     (--loader-jar) your installed dev loader is in config/devchannel/loaders.json and meets the release's loader.min
Exit code 0 = valid (and, when given, the build matches and the loader is official and new enough), 1 = not.
Shared test vectors with the Java loader and the browser verifier: tools/devchannel/test-vectors/devchannel.json.
"""
import argparse
import base64
import calendar
import hashlib
import json
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

NAMESPACE = "notevocal-dev"
APPLICATION = "ssh:notevocal-dev"
SK_TYPE = "sk-ssh-ed25519@openssh.com"
ED_TYPE = "ssh-ed25519"
CHANNEL = "notevocal-dev"
STREAM = "devrelease"
DEFAULT_BASE = "https://noteblock.kr/dev/notevocal"
FILES_AUDIT = "https://files.noteblock.kr/audit/"
DOH = "https://cloudflare-dns.com/dns-query?name=_audit-keys.noteblock.kr&type=TXT"
MAX_VALID_MS = 30 * 86_400_000
RECORD_SKEW_MS = 600_000
FUTURE_MS = 120_000
CTX_RECORD, CTX_CKPT, CTX_COSIG = (b"mcvps-audit/1/record", b"mcvps-audit/1/checkpoint", b"mcvps-audit/1/cosig")
HEX64 = re.compile(r"^[0-9a-f]{64}$")
COMMIT = re.compile(r"^[0-9a-f]{40}$")
SALT = re.compile(r"^[0-9a-f]{32}$")
SOURCE_REPO = re.compile(r"^https://github\.com/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")


class Refused(Exception):
    pass


class Warned(Exception):
    """A check that could not be made (offline, rate limit): shown as WARN, never changes the verdict."""


# ------------------------------------------------------------------ Ed25519
try:  # a real library when there is one
    from cryptography.exceptions import InvalidSignature
    from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey

    def _lib_verify(pub, msg, sig):
        try:
            Ed25519PublicKey.from_public_bytes(pub).verify(sig, msg)
            return True
        except (InvalidSignature, ValueError):
            return False
except ImportError:  # pragma: no cover - exercised by tests through ed_verify(use_lib=False)
    _lib_verify = None

_P = 2**255 - 19
_L = 2**252 + 27742317777372353535851937790883648493
_D = -121665 * pow(121666, _P - 2, _P) % _P
_I = pow(2, (_P - 1) // 4, _P)


def _add(a, b):
    x1, y1, z1, t1 = a
    x2, y2, z2, t2 = b
    A, B = (y1 - x1) * (y2 - x2) % _P, (y1 + x1) * (y2 + x2) % _P
    C, DD = 2 * t1 * t2 * _D % _P, 2 * z1 * z2 % _P
    E, F, G, H = B - A, DD - C, DD + C, B + A
    return (E * F % _P, G * H % _P, F * G % _P, E * H % _P)


def _mul(s, pt):
    q = (0, 1, 1, 0)
    while s:
        if s & 1:
            q = _add(q, pt)
        pt = _add(pt, pt)
        s >>= 1
    return q


def _recover_x(y, sign):
    if y >= _P:
        return None
    x2 = (y * y - 1) * pow(_D * y * y + 1, _P - 2, _P) % _P
    if x2 == 0:
        return None if sign else 0
    x = pow(x2, (_P + 3) // 8, _P)
    if (x * x - x2) % _P:
        x = x * _I % _P
    if (x * x - x2) % _P:
        return None
    return x if x & 1 == sign else _P - x


def _decode(b):
    y = int.from_bytes(b, "little")
    sign, y = y >> 255, y & ((1 << 255) - 1)
    x = _recover_x(y, sign)
    return None if x is None else (x, y, 1, x * y % _P)


_GY = 4 * pow(5, _P - 2, _P) % _P
_GX = _recover_x(_GY, 0)
_BASE = (_GX, _GY, 1, _GX * _GY % _P)


def ed_verify(pub, msg, sig, use_lib=True):
    """RFC 8032 pure Ed25519; S >= L and non-canonical encodings are refused."""
    if len(pub) != 32 or len(sig) != 64:
        return False
    if use_lib and _lib_verify is not None:
        return _lib_verify(pub, msg, sig)
    A, R = _decode(pub), _decode(sig[:32])
    s = int.from_bytes(sig[32:], "little")
    if A is None or R is None or s >= _L:
        return False
    k = int.from_bytes(hashlib.sha512(sig[:32] + pub + msg).digest(), "little") % _L
    lhs, rhs = _mul(s, _BASE), _add(R, _mul(k, A))
    return (lhs[0] * rhs[2] - rhs[0] * lhs[2]) % _P == 0 and (lhs[1] * rhs[2] - rhs[1] * lhs[2]) % _P == 0


# ------------------------------------------------------------------ small helpers
def _s(b):
    return len(b).to_bytes(4, "big") + b


class _Rd:
    def __init__(self, b):
        self.b, self.i = b, 0

    def take(self, n):
        if n < 0 or self.i + n > len(self.b):
            raise Refused("truncated SSH structure")
        out = self.b[self.i:self.i + n]
        self.i += n
        return out

    def u32(self):
        return int.from_bytes(self.take(4), "big")

    def string(self):
        return self.take(self.u32())

    def done(self):
        return self.i == len(self.b)


def parse_iso(s):
    if not isinstance(s, str) or not re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ", s):
        raise Refused("bad timestamp %r" % (s,))
    return calendar.timegm(time.strptime(s, "%Y-%m-%dT%H:%M:%SZ")) * 1000


def _no_dupes(pairs):
    d = {}
    for k, v in pairs:
        if k in d:
            raise ValueError("duplicate key %r" % k)
        d[k] = v
    return d


def parse_json(raw):
    return json.loads(raw, object_pairs_hook=_no_dupes, parse_float=lambda x: (_ for _ in ()).throw(ValueError("no floats")))


def vkey(v):
    return tuple(int(x) if x.isdigit() else x for x in re.split(r"[.+-]", v))


def b64(s, what):
    try:
        return base64.b64decode(s, validate=True)
    except (ValueError, TypeError) as e:
        raise Refused("%s is not base64" % what) from e


# ------------------------------------------------------------------ signature
def check_signature(sig_text, manifest, pins, use_lib=True):
    m = re.fullmatch(r"-----BEGIN SSH SIGNATURE-----\r?\n([A-Za-z0-9+/=\r\n]+?)\r?\n?-----END SSH SIGNATURE-----\r?\n?", sig_text)
    if not m:
        raise Refused("not an armored SSHSIG")
    r = _Rd(b64("".join(m.group(1).split()), "signature"))
    if r.take(6) != b"SSHSIG" or r.u32() != 1:
        raise Refused("not an SSHSIG v1")
    blob, ns, _reserved = r.string(), r.string(), r.string()
    hashalg = r.string().decode("ascii", "replace")
    sigblob = r.string()
    if not r.done():
        raise Refused("trailing bytes in the SSHSIG")
    if ns != NAMESPACE.encode():
        raise Refused("wrong namespace (not %s)" % NAMESPACE)
    if hashalg not in ("sha256", "sha512"):
        raise Refused("unsupported hash %s" % hashalg)
    signer = next((s for s in pins["signers"] if b64(s["key"], "pinned key") == blob), None)
    if signer is None:
        raise Refused("the signing key is not one of the pinned keys")
    kr = _Rd(blob)
    ktype = kr.string().decode("ascii", "replace")
    pub = kr.string()
    app = kr.string().decode("utf-8", "replace") if ktype == SK_TYPE else None
    if ktype not in (SK_TYPE, ED_TYPE) or len(pub) != 32 or not kr.done():
        raise Refused("unsupported or malformed public key")
    sr = _Rd(sigblob)
    if sr.string().decode("ascii", "replace") != ktype:
        raise Refused("signature type differs from the key type")
    sig = sr.string()
    signed = b"SSHSIG" + _s(ns) + _s(b"") + _s(hashalg.encode()) + _s(hashlib.new(hashalg, manifest).digest())
    detail = "key %s (%s)" % (signer["id"], ktype)
    if ktype == SK_TYPE:
        flags, counter = sr.take(1)[0], sr.take(4)
        if not sr.done():
            raise Refused("trailing bytes in the signature blob")
        if app != APPLICATION:
            raise Refused("key application is %r, expected %r" % (app, APPLICATION))
        if not flags & 1:
            raise Refused("no user presence (touch) flag")
        if signer.get("uv") and not flags & 4:
            raise Refused("no user verification (PIN) flag")
        data = hashlib.sha256(app.encode()).digest() + bytes([flags]) + counter + hashlib.sha256(signed).digest()
        detail += ", touch%s, counter %d" % (" + PIN" if flags & 4 else "", int.from_bytes(counter, "big"))
    else:
        if not sr.done():
            raise Refused("trailing bytes in the signature blob")
        data = signed
    if not ed_verify(pub, data, sig, use_lib):
        raise Refused("the signature does not match the manifest bytes")
    return detail


# ------------------------------------------------------------------ audit proof
def _leaf(h):
    return hashlib.sha256(b"\x00" + h).digest()


def _node(a, b):
    return hashlib.sha256(b"\x01" + a + b).digest()


def merkle_root(index, size, rec_hash, path):
    """RFC 9162 2.1.3.2; None when the path does not fit."""
    if index >= size:
        return None
    fn, sn, r = index, size - 1, _leaf(rec_hash)
    for p in path:
        if sn == 0:
            return None
        if fn & 1 or fn == sn:
            r = _node(p, r)
            if not fn & 1:
                while not fn & 1 and fn != 0:
                    fn >>= 1
                    sn >>= 1
        else:
            r = _node(r, p)
        fn >>= 1
        sn >>= 1
    return r if sn == 0 else None


def _ed_ctx(pub_b64, ctx, body, sig_b64, what, use_lib):
    h = hashlib.sha256(body.encode("utf-8")).digest()
    if not ed_verify(b64(pub_b64, "pinned key"), ctx + b"\x00" + h, b64(sig_b64, what + " signature"), use_lib):
        raise Refused("bad %s signature" % what)
    return h


def _pinned(lst, key_id, what):
    k = next((k for k in lst if k["key_id"] == key_id), None)
    if k is None:
        raise Refused("%s key %s is not pinned" % (what, key_id))
    return k["pub"]


def check_proof(proof_raw, manifest_raw, manifest, pins, now, use_lib=True):
    try:
        p = parse_json(proof_raw)
        if p["schema"] != 1:
            raise ValueError("schema")
        rec, ck, cs = (parse_json(p[k]["body_jcs"]) for k in ("record", "checkpoint", "cosig"))
        inc = p["inclusion"]
        path = [bytes.fromhex(x) for x in inc["path"]]
        index, size = inc["index"], inc["size"]
        if not all(isinstance(x, int) and not isinstance(x, bool) for x in (index, size)):
            raise ValueError("index/size")
    except (ValueError, KeyError, TypeError) as e:
        raise Refused("malformed proof (%s)" % e) from e
    audit = pins["audit"]
    msha = hashlib.sha256(manifest_raw).hexdigest()
    if p.get("manifest_sha256") != msha:
        raise Refused("the proof is for another manifest")
    sk = audit["streamKey"]
    if rec.get("stream") != STREAM or rec.get("event") != "release" or rec.get("key_id") != sk["key_id"]:
        raise Refused("the record is not a devrelease release record of the pinned key")
    d = rec.get("data") or {}
    if d.get("channel") != CHANNEL or d.get("manifest_seq") != manifest["seq"] or d.get("manifest_sha256") != msha:
        raise Refused("the record names another manifest")
    if abs(rec["ts"] - parse_iso(manifest["issued"])) > RECORD_SKEW_MS:
        raise Refused("the record's time is far from the manifest's issue time")
    rh = _ed_ctx(sk["pub"], CTX_RECORD, p["record"]["body_jcs"], p["record"]["sig"], "record", use_lib)
    root = merkle_root(index, size, rh, path)
    if root is None:
        raise Refused("the Merkle path does not fit")
    ch = _ed_ctx(_pinned(audit["collector"], ck.get("key_id"), "collector"), CTX_CKPT, p["checkpoint"]["body_jcs"], p["checkpoint"]["sig"], "checkpoint", use_lib)
    e = next((e for e in ck.get("streams", []) if e.get("stream") == rec["stream"] and e.get("boot") == rec["boot"]), None)
    if not e or not e["from"] <= rec["seq"] <= e["to"] or e["to"] - e["from"] + 1 != size or rec["seq"] - e["from"] != index or e["root"] != root.hex():
        raise Refused("the checkpoint does not contain the record")
    if ck["ts"] < rec["ts"] or ck["ts"] > now + FUTURE_MS:
        raise Refused("the checkpoint's time is implausible")
    if cs.get("obj") != "cosig" or cs.get("ckpt") != ck["id"] or cs.get("ckpt_hash") != ch.hex():
        raise Refused("the witness cosignature is for another checkpoint")
    _ed_ctx(_pinned(audit["witness"], cs.get("key_id"), "witness"), CTX_COSIG, p["cosig"]["body_jcs"], p["cosig"]["sig"], "witness cosignature", use_lib)
    if cs["ts"] < ck["ts"]:
        raise Refused("the cosignature predates the checkpoint")
    return "record in checkpoint #%d (%s), cosigned by %s" % (ck["id"], time.strftime("%Y-%m-%d %H:%M:%SZ", time.gmtime(ck["ts"] / 1000)), cs["key_id"])


# ------------------------------------------------------------------ manifest and module
def check_manifest(raw, now, uuid=None, mc=None, loader=None, last_seq=None):
    try:
        m = parse_json(raw)
    except ValueError as e:
        raise Refused("manifest is not valid JSON (%s)" % e) from e
    if not isinstance(m, dict) or m.get("schema") != 1 or m.get("channel") != CHANNEL:
        raise Refused("wrong manifest schema or channel")
    seq = m.get("seq")
    if not isinstance(seq, int) or isinstance(seq, bool) or seq < 1:
        raise Refused("bad seq")
    issued, expires = parse_iso(m.get("issued")), parse_iso(m.get("expires"))
    if expires <= issued or expires - issued > MAX_VALID_MS:
        raise Refused("validity window is longer than 30 days")
    if now >= expires:
        raise Refused("expired on %s" % m["expires"])
    if issued > now + FUTURE_MS:
        raise Refused("issued in the future")
    if last_seq is not None and seq <= last_seq:
        raise Refused("seq %d is not newer than the last accepted %d" % (seq, last_seq))
    rev = m.get("revoked")
    if not isinstance(rev, list) or not all(isinstance(x, int) and not isinstance(x, bool) for x in rev):
        raise Refused("bad revoked list")
    if seq in rev:
        raise Refused("seq %d is revoked" % seq)
    if mc is not None and mc not in (m.get("mc") or []):
        raise Refused("Minecraft %s is not supported by this release" % mc)
    lo = (m.get("loader") or {}).get("min")
    if loader is not None and lo and vkey(loader) < vkey(lo):
        raise Refused("loader %s is older than %s" % (loader, lo))
    if ("allow" in m) == ("allow_hashed" in m):
        raise Refused("a manifest has exactly one of allow and allow_hashed")
    if "allow" in m:
        allow = m["allow"]
        if not isinstance(allow, list):
            raise Refused("bad allow list")
        listed = lambda u: u.lower() in {str(a).lower() for a in allow}  # noqa: E731
    else:
        h = m["allow_hashed"]
        if not (isinstance(h, dict) and isinstance(h.get("salt"), str) and SALT.match(h["salt"]) and isinstance(h.get("sha256"), list)
                and all(isinstance(x, str) and HEX64.match(x) for x in h["sha256"])):
            raise Refused("bad allow_hashed")
        listed = lambda u: tester_hash(h["salt"], u) in h["sha256"]  # noqa: E731
    if uuid is not None and not listed(uuid):
        raise Refused("this account is not on the tester list")
    mod = m.get("module")
    if not (isinstance(mod, dict) and isinstance(mod.get("version"), str) and isinstance(mod.get("url"), str)
            and HEX64.match(str(mod.get("sha256"))) and isinstance(mod.get("size"), int) and not isinstance(mod.get("size"), bool) and mod["size"] > 0):
        raise Refused("bad module entry")
    if not re.fullmatch(r"[A-Za-z0-9._+-]+\.jar", mod["url"]):
        raise Refused("module url must be a plain file name")
    if "natives" in m:
        check_natives_entry(m["natives"], lo)
    return m


PLATFORMS = ("windows-x86_64", "linux-x86_64", "macos-aarch64", "macos-x86_64")
NATIVES_LOADER_MIN = "0.3.0"
NATIVE_URL = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._+-]{0,127}$")


def _is_int(x):
    return isinstance(x, int) and not isinstance(x, bool)


def check_natives_entry(n, lo):
    """`natives` of the manifest: exactly version, abi, files; only the four known platforms; each file exactly url, size, sha256;
    and loader.min >= 0.3.0 (an older loader would ignore the field)."""
    if not (isinstance(n, dict) and set(n) == {"version", "abi", "files"}):
        raise Refused("natives must be exactly version, abi, files")
    if not (isinstance(n["version"], str) and NATIVE_URL.match(n["version"])):
        raise Refused("bad natives version")
    if not (_is_int(n["abi"]) and n["abi"] >= 1):
        raise Refused("bad natives abi")
    files = n["files"]
    if not (isinstance(files, dict) and files):
        raise Refused("natives has no files")
    for plat, f in files.items():
        if plat not in PLATFORMS:
            raise Refused("unknown natives platform %s" % plat)
        if not (isinstance(f, dict) and set(f) == {"url", "size", "sha256"}):
            raise Refused("natives file entry must be exactly url, size, sha256")
        if not (isinstance(f["url"], str) and NATIVE_URL.match(f["url"])):
            raise Refused("natives url must be a plain file name")
        if not (_is_int(f["size"]) and f["size"] > 0):
            raise Refused("bad natives size")
        if not (isinstance(f["sha256"], str) and HEX64.match(f["sha256"])):
            raise Refused("bad natives sha256")
    if not lo or vkey(lo) < vkey(NATIVES_LOADER_MIN):
        raise Refused("a release with natives needs loader.min %s or newer" % NATIVES_LOADER_MIN)


def check_native_files(manifest, files):
    """files = {platform: bytes | None} of what was fetched; None = the file could not be fetched."""
    n = manifest.get("natives")
    if n is None:
        return "this release carries no native files (the loader's built-in engine)"
    done = []
    for plat in PLATFORMS:
        if plat not in n["files"] or plat not in files:
            continue
        f, b = n["files"][plat], files[plat]
        if b is None:
            raise Refused("the file for %s is missing (%s)" % (plat, f["url"]))
        if len(b) != f["size"] or hashlib.sha256(b).hexdigest() != f["sha256"]:
            raise Refused("the file for %s differs from the manifest (size or sha256)" % plat)
        done.append(plat)
    if not done:
        raise Refused("no native file was checked")
    return "natives %s, abi %d: %s match size and sha256" % (n["version"], n["abi"], ", ".join(done))


def match_native_file(manifest, data):
    """Which platform entry is this file? Answers by SHA-256 and size."""
    n = manifest.get("natives")
    if n is None:
        raise Refused("this release carries no native files")
    h = hashlib.sha256(data).hexdigest()
    hit = [p for p in PLATFORMS if p in n["files"] and n["files"][p]["sha256"] == h and n["files"][p]["size"] == len(data)]
    if not hit:
        raise Refused("sha256 %s matches no native file of this release" % h)
    return "same bytes as the release's %s (%s)" % (", ".join(hit), n["files"][hit[0]]["url"])


def canonical_uuid(u):
    u = u.strip().lower()
    return "%s-%s-%s-%s-%s" % (u[:8], u[8:12], u[12:16], u[16:20], u[20:]) if re.fullmatch(r"[0-9a-f]{32}", u) else u


def tester_hash(salt, uuid):
    """SHA-256 over UTF-8 of 'notevocal-dev-tester/v1\n' + salt + '\n' + uuid (lowercase, dashes)."""
    return hashlib.sha256(("notevocal-dev-tester/v1\n" + salt + "\n" + canonical_uuid(uuid)).encode("utf-8")).hexdigest()


def tester_count(m):
    return len(m["allow_hashed"]["sha256"]) if "allow_hashed" in m else len(m["allow"])


def source_of(manifest):
    """module.source when well formed (repo URL, 40-hex commit), else None: informational, like the loader."""
    s = (manifest.get("module") or {}).get("source")
    if isinstance(s, dict) and isinstance(s.get("repo"), str) and isinstance(s.get("commit"), str) \
            and SOURCE_REPO.match(s["repo"]) and COMMIT.match(s["commit"]):
        return s
    return None


def check_module(manifest, jar):
    mod = manifest["module"]
    if len(jar) != mod["size"] or hashlib.sha256(jar).hexdigest() != mod["sha256"]:
        raise Refused("size %d / sha256 %s differ from the manifest (%d / %s)" % (len(jar), hashlib.sha256(jar).hexdigest()[:16], mod["size"], mod["sha256"][:16]))
    return "%d bytes, sha256 %s" % (len(jar), mod["sha256"])


# ------------------------------------------------------------------ online cross-check of the pinned audit keys
def registry_fingerprint(reg):
    """SHA-256 of JCS(registry): the registry holds only strings, ints, null and plain ASCII keys, so sorted compact JSON is its JCS."""
    return hashlib.sha256(json.dumps(reg, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")).hexdigest()


def txt_pin(answer):
    for a in answer.get("Answer") or []:
        if a.get("type") != 16 or not isinstance(a.get("data"), str):
            continue
        text = "".join(re.findall(r'"((?:[^"\\]|\\.)*)"', a["data"])) or a["data"]
        m = re.fullmatch(r"v=mcvps-audit1 keys=([0-9a-f]{64})", text)
        if m:
            return m.group(1)
    return None


def check_keys(pins, registry, dns_pin):
    """The pinned collector, witness and stream keys are in the registry that the DNS TXT record pins, with the same role
    and key bytes, not revoked. `registry` and `dns_pin` come from the network (or a test)."""
    if dns_pin is None:
        raise Refused("no DNS TXT pin to compare with")
    fp = registry_fingerprint(registry)
    if fp != dns_pin:
        raise Refused("files.noteblock.kr's registry (%s) is not the one the DNS TXT record pins (%s)" % (fp[:16], dns_pin[:16]))
    by_id = {k["key_id"]: k for k in registry["keys"]}
    audit = pins["audit"]
    wanted = [(audit["streamKey"], "stream")] + [(k, "collector") for k in audit["collector"]] + [(k, "witness") for k in audit["witness"]]
    for k, role in wanted:
        r = by_id.get(k["key_id"])
        if r is None or r["pub"] != k["pub"] or r["role"] != role:
            raise Refused("pinned %s key %s is not in the published registry" % (role, k["key_id"]))
        if r.get("revoked"):
            raise Refused("pinned %s key %s is revoked in the published registry" % (role, k["key_id"]))
    return "registry serial %d (%s) pinned by DNS TXT; %d pinned keys match" % (registry["serial"], fp[:16], len(wanted))


# ------------------------------------------------------------------ the whole check
def source_repo_parts(source):
    m = re.fullmatch(r"https://github\.com/([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+)", source["repo"])
    return m.group(1), m.group(2)


def check_source(manifest, version, tag_result):
    """The public repo's tag `notevocal-module-<version>` must name the manifest's `module.source.commit`.
    tag_result: {"commit": sha} | {"missing": True} | {"unreachable": reason} (made by fetch_source_tag or a test)."""
    src = source_of(manifest)
    if src is None:
        raise Warned("this release names no source (module.source)")
    if tag_result is None or "unreachable" in tag_result:
        raise Warned("could not read the tag from GitHub (%s)" % (tag_result or {}).get("unreachable", "offline"))
    if tag_result.get("missing"):
        raise Refused("the repository has no tag notevocal-module-%s" % version)
    if tag_result["commit"] != src["commit"]:
        raise Refused("tag notevocal-module-%s names %s, the manifest says %s" % (version, tag_result["commit"][:12], src["commit"][:12]))
    return "tag notevocal-module-%s = commit %s of %s" % (version, src["commit"][:12], src["repo"])


def load_loaders(path):
    d = json.loads(Path(path).read_text(encoding="utf-8"))
    return d["loaders"]


def check_loader(loader_jar, loaders, manifest):
    """A loader jar the tester installed: is it one of ours (SHA-256 of the file), and does it meet the release's loader.min?"""
    h = hashlib.sha256(loader_jar).hexdigest()
    entry = next((l for l in loaders if l["sha256"] == h), None)
    if entry is None:
        raise Refused("sha256 %s is not in the official loader list" % h)
    lo = (manifest.get("loader") or {}).get("min") if manifest else None
    if lo and vkey(entry["version"]) < vkey(lo):
        raise Refused("official loader %s, but this release needs %s or newer" % (entry["version"], lo))
    return "official loader %s%s" % (entry["version"], (", meets the required %s" % lo) if lo else "")


def _natives_info(manifest):
    """Display copy of `natives` when it has the expected shape (the manifest step is what refuses a bad one)."""
    n = manifest.get("natives")
    if not (isinstance(n, dict) and isinstance(n.get("files"), dict)):
        return None
    return {"version": n.get("version"), "abi": n.get("abi"),
            "files": {p: {"url": f.get("url"), "size": f.get("size"), "sha256": f.get("sha256")} for p, f in n["files"].items() if isinstance(f, dict)}}


STEP_TITLES = {"signature": "서명 (YubiKey)", "proof": "감사 기록 포함 증명", "manifest": "릴리스 규칙", "module": "모듈 파일",
               "build": "내가 빌드한 파일과 비교", "keys": "공개 키 교차 확인",
               "source": "소스 저장소 교차 확인", "loader": "내 로더 jar 확인",
               "natives": "네이티브 파일", "nativefile": "내 네이티브 파일과 비교"}
KINDS = ("signature", "proof", "manifest", "module", "natives", "keys", "source")


def verify(manifest_raw, sig_text, proof_raw, pins, *, now, jar=None, local_jar=None, uuid=None, mc=None, loader=None,
           last_seq=None, keys_check=None, source_check=None, loader_jar=None, loaders=None, use_lib=True,
           natives_files=None, local_native=None):
    """Every step is run; `kind` is the first failed release step ('ok' when none): signature, proof, manifest, module, keys."""
    steps, info = [], {}

    def run(name, fn, *a, skip=None):
        if skip:
            steps.append({"id": name, "title": STEP_TITLES[name], "status": "SKIP", "detail": skip})
            return None
        try:
            detail = fn(*a)
            steps.append({"id": name, "title": STEP_TITLES[name], "status": "PASS", "detail": detail or ""})
            return detail
        except Warned as e:
            steps.append({"id": name, "title": STEP_TITLES[name], "status": "WARN", "detail": str(e)})
        except Refused as e:
            steps.append({"id": name, "title": STEP_TITLES[name], "status": "FAIL", "detail": str(e)})
        except (ValueError, KeyError, TypeError, AttributeError) as e:  # malformed input is a refusal, never a crash
            steps.append({"id": name, "title": STEP_TITLES[name], "status": "FAIL", "detail": "malformed input (%s: %s)" % (type(e).__name__, e)})
        return None

    run("signature", check_signature, sig_text, manifest_raw, pins, use_lib)
    manifest = None
    try:
        manifest = parse_json(manifest_raw)
        m = manifest["module"]
        info = {"seq": manifest["seq"], "issued": manifest["issued"], "expires": manifest["expires"], "version": m["version"],
                "sha256": m["sha256"], "size": m["size"], "testers": tester_count(manifest), "loader_min": (manifest.get("loader") or {}).get("min"),
                "mc": manifest.get("mc"), "source": source_of(manifest), "revoked": manifest.get("revoked"), "notes": manifest.get("notes"),
                "natives": _natives_info(manifest)}
    except (ValueError, KeyError, TypeError, AttributeError):
        pass
    def proof():
        if manifest is None:
            raise Refused("manifest unreadable")
        return check_proof(proof_raw, manifest_raw, manifest, pins, now, use_lib)
    run("proof", proof)
    checked = None

    def rules():
        nonlocal checked
        checked = check_manifest(manifest_raw, now, uuid, mc, loader, last_seq)
        return "seq %d, valid until %s, %d testers" % (checked["seq"], checked["expires"], tester_count(checked))
    run("manifest", rules)
    run("module", lambda: check_module(checked, jar), skip=None if checked and jar is not None else ("no jar given" if jar is None else "manifest refused"))
    run("natives", lambda: check_native_files(checked, natives_files),
        skip=None if checked and (natives_files is not None or "natives" not in checked) else ("manifest refused" if not checked else "not fetched (the page fetches them; the CLI reads them next to the manifest)"))
    run("keys", lambda: check_keys(pins, keys_check[0], keys_check[1]), skip=None if keys_check else "not requested (--online)")
    parsed = checked or manifest
    run("source", lambda: check_source(parsed, parsed["module"]["version"], source_check), skip=None if source_check is not None and parsed else "not requested (--online)")
    run("loader", lambda: check_loader(loader_jar, loaders, parsed), skip=None if loader_jar is not None else "no loader jar given (--loader-jar)")
    build = None
    if local_jar is not None and manifest:
        ok = hashlib.sha256(local_jar).hexdigest() == manifest["module"]["sha256"] and len(local_jar) == manifest["module"]["size"]
        build = ok
        steps.append({"id": "build", "title": STEP_TITLES["build"], "status": "PASS" if ok else "FAIL",
                      "detail": ("same bytes as the release" if ok else "sha256 %s differs from the release's %s" % (hashlib.sha256(local_jar).hexdigest(), manifest["module"]["sha256"]))})
    if local_native is not None:
        run("nativefile", lambda: match_native_file(parsed, local_native), skip=None if parsed else "manifest unreadable")
    kind = next((s["id"] for s in steps if s["status"] == "FAIL" and s["id"] in KINDS), "ok")
    return {"verdict": "VALID" if kind == "ok" else "INVALID", "kind": kind, "steps": steps, "info": info, "build_matches": build}


# ------------------------------------------------------------------ CLI
def fetch(url, timeout=30):
    req = urllib.request.Request(url, headers={"Cache-Control": "no-cache", "User-Agent": "notevocal-verify-release"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def _load_pins(path):
    pins = json.loads(Path(path).read_text(encoding="utf-8"))
    if not pins.get("signers"):
        raise SystemExit("%s pins no signer" % path)
    return pins


def _find_loaders(arg):
    if arg:
        return arg
    here = Path(__file__).resolve().parent
    for c in (here / "loaders.json", here.parent / "config" / "devchannel" / "loaders.json", here.parent.parent / "config" / "devchannel" / "loaders.json"):
        if c.exists():
            return c
    raise SystemExit("loaders.json not found: pass --loaders (config/devchannel/loaders.json of the public repo)")


def _find_pins(arg):
    if arg:
        return arg
    here = Path(__file__).resolve().parent
    for c in (here / "pins.json", here.parent / "config" / "devchannel" / "pins.json", here.parent.parent / "config" / "devchannel" / "pins.json"):
        if c.exists():
            return c
    raise SystemExit("pins.json not found: pass --pins (it is config/devchannel/pins.json of the public repo)")


def fetch_source_tag(source, version):
    """GitHub API: the commit the public repo's tag notevocal-module-<version> names. {"commit"} | {"missing"} | {"unreachable"}."""
    owner, repo = source_repo_parts(source)
    base = "https://api.github.com/repos/%s/%s/git/" % (owner, repo)
    try:
        try:
            ref = json.loads(fetch(base + "ref/tags/notevocal-module-" + version))
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return {"missing": True}
            raise
        obj = ref["object"]
        if obj["type"] == "tag":  # an annotated tag: one more hop to the commit
            obj = json.loads(fetch(base + "tags/" + obj["sha"]))["object"]
        return {"commit": obj["sha"]}
    except (OSError, ValueError, KeyError, urllib.error.URLError) as e:
        return {"unreachable": str(e)[:80]}


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    src = ap.add_mutually_exclusive_group()
    src.add_argument("--base", default=DEFAULT_BASE)
    src.add_argument("--dir")
    ap.add_argument("--pins")
    ap.add_argument("--jar", help="a module jar you built yourself: compared with the release (and used as the module when --dir has none)")
    ap.add_argument("--online", action="store_true", help="also compare the pinned audit keys with the DNS TXT pin and the module source tag with GitHub")
    ap.add_argument("--loader-jar", help="the dev loader jar you installed: is it an official one, and new enough for this release?")
    ap.add_argument("--loaders", help="loaders.json (default: config/devchannel/loaders.json of the repo, or next to this script)")
    ap.add_argument("--native-platform", action="append", choices=PLATFORMS,
                    help="check only this platform's native file (repeatable; default: every platform the release lists)")
    ap.add_argument("--native-file", help="a native file you have: which platform entry of the release is it?")
    ap.add_argument("--uuid")
    ap.add_argument("--mc")
    ap.add_argument("--loader")
    ap.add_argument("--last-seq", type=int)
    ap.add_argument("--now", help="ISO time, for replaying an old release (default: now)")
    ap.add_argument("--json", action="store_true")
    a = ap.parse_args(argv)
    pins = _load_pins(_find_pins(a.pins))
    now = parse_iso(a.now) if a.now else int(time.time() * 1000)
    try:
        if a.dir:
            d = Path(a.dir)
            read = lambda n: (d / n).read_bytes()  # noqa: E731
        else:
            read = lambda n: fetch(a.base.rstrip("/") + "/" + n)  # noqa: E731
        manifest_raw, sig, proof = read("manifest.json"), read("manifest.json.sig").decode("utf-8"), read("manifest.proof.json")
        manifest = parse_json(manifest_raw)
        jar = None
        try:
            jar = read(manifest["module"]["url"])
        except (OSError, urllib.error.URLError, KeyError, TypeError):
            pass
    except (OSError, urllib.error.URLError, ValueError, KeyError, TypeError) as e:
        raise SystemExit("cannot read the release: %s" % e)
    natives_files = None
    n = manifest.get("natives") if isinstance(manifest, dict) else None
    if isinstance(n, dict) and isinstance(n.get("files"), dict):
        natives_files = {}
        for plat, f in n["files"].items():
            if a.native_platform and plat not in a.native_platform:
                continue
            try:
                natives_files[plat] = read(f["url"])
            except (OSError, urllib.error.URLError, KeyError, TypeError):
                natives_files[plat] = None
    keys_check = None
    if a.online:
        try:
            dns = txt_pin(json.loads(fetch(DOH)))
            keys_check = (json.loads(fetch(FILES_AUDIT + "keys.json")), dns)
        except (OSError, ValueError, urllib.error.URLError) as e:
            raise SystemExit("--online: cannot read the public keys (%s)" % e)
    local = Path(a.jar).read_bytes() if a.jar else None
    source_check = fetch_source_tag(source_of(manifest), manifest["module"]["version"]) if a.online and source_of(manifest) else ({"unreachable": "no module.source"} if a.online else None)
    loader_jar = Path(a.loader_jar).read_bytes() if a.loader_jar else None
    loaders = load_loaders(_find_loaders(a.loaders)) if loader_jar is not None else None
    rep = verify(manifest_raw, sig, proof, pins, now=now, jar=jar, local_jar=local, uuid=a.uuid, mc=a.mc, loader=a.loader,
                 last_seq=a.last_seq, keys_check=keys_check, source_check=source_check, loader_jar=loader_jar, loaders=loaders,
                 natives_files=natives_files, local_native=Path(a.native_file).read_bytes() if a.native_file else None)
    if a.json:
        print(json.dumps(rep, indent=2, ensure_ascii=False))
    else:
        for s in rep["steps"]:
            print("%-5s %-22s %s" % (s["status"], s["id"], s["detail"]))
        i = rep["info"]
        if i:
            print("\nrelease seq %s, module %s, sha256 %s\n  issued %s, expires %s, %s testers, loader >= %s, Minecraft %s" % (
                i["seq"], i["version"], i["sha256"], i["issued"], i["expires"], i["testers"], i["loader_min"], ",".join(i["mc"] or [])))
            if i.get("natives"):
                nn = i["natives"]
                print("  natives %s, abi %s" % (nn["version"], nn["abi"]))
                for plat, f in nn["files"].items():
                    print("    %-15s %9s bytes  %s  %s" % (plat, f["size"], f["sha256"], f["url"]))
            if i["source"]:
                print("  source %s @ %s" % (i["source"]["repo"], i["source"]["commit"]))
            for n in i.get("notes") or []:
                print("  note: %s" % n)
            if i.get("revoked"):
                print("  revoked seqs: %s" % ", ".join(str(x) for x in i["revoked"]))
        print("\nVERDICT: %s%s" % (rep["verdict"], "" if rep["kind"] == "ok" else " (first failure: %s)" % rep["kind"]))
    loader_bad = any(st["id"] in ("loader", "nativefile") and st["status"] == "FAIL" for st in rep["steps"])
    return 0 if rep["verdict"] == "VALID" and rep["build_matches"] is not False and not loader_bad else 1


if __name__ == "__main__":
    sys.exit(main())
