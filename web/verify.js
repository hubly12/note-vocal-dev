/* The browser verifier of mcvps-audit v1 evidence bundles (/verify, docs/audit-log.md section 7.3).
   A port of tools/audit/verify.py that gives the same report word for word (tools/audit/test-verify.cjs holds them
   to that). The bundle is read in this page only: nothing is uploaded. WebCrypto does SHA-1/256/384/512, Ed25519
   (with a pure-JS fallback for browsers without it), RSASSA-PKCS1-v1_5 and ECDSA P-384; DecompressionStream reads the
   zip. With "online check" ticked the page asks cloudflare-dns.com (DNS TXT pin) and files.noteblock.kr/audit/.
   Public file: it holds no admin address or data. Bundle text is only ever set as text, never as HTML. */
'use strict';

const AuditVerify = (() => {
  const SAFE = Number.MAX_SAFE_INTEGER;
  const ZERO = '0'.repeat(64);
  const FREETSA_CA_SHA256 = 'a6379e7cecc05faa3cbf076013d745e327bbbaa38c0b9af22469d4701d18aabc';
  const DOH_URL = 'https://cloudflare-dns.com/dns-query?name=_audit-keys.noteblock.kr&type=TXT';
  const FILES_URL = 'https://files.noteblock.kr/audit/';
  const TOLERANCE_MS = 10000;
  const MAX_RECORD = 1 << 20;
  const MAX_DEPTH = 512;

  const RE_STREAM = /^[a-z][a-z0-9-]{0,31}$/;
  const RE_EVENT = /^[a-z][a-z0-9_]{0,31}$/;
  const RE_UUID7 = /^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
  const RE_UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
  const RE_HEX64 = /^[0-9a-f]{64}$/;
  const RE_KEY_ID = /^[a-z][a-z0-9-]{0,31}:[0-9a-f]{16}$/;
  const RE_FIELD = /^[a-z][a-z0-9_]{0,31}$/;
  const RE_SALT = /^[0-9a-f]{32}$/;
  const RE_B64 = /^[A-Za-z0-9+/]*={0,2}$/;
  const RE_INT64 = /^-?(?:0|[1-9][0-9]{0,18})$/;
  const RE_FILE = /^(?:records\.jsonl|proofs\.jsonl|checkpoints\.jsonl|keys\.json|annex\.jsonl|mojang\/sigs\.jsonl|mojang\/publickeys\.json|tsa\/(?:0|[1-9][0-9]{0,15})\.tsr|tsa\/freetsa-cacert\.pem|tsa\/freetsa-tsa\.crt|VERIFY\.md|verify\.py)$/;
  const REQUIRED = ['checkpoints.jsonl', 'keys.json', 'proofs.jsonl', 'records.jsonl'];
  const ACTOR_KINDS = ['player', 'console', 'rcon', 'plugin', 'anonymous'];
  const NOT_AUDITED = ['limbo', 'nameless'];
  const SINGLE_OBSERVER = ['sign_edit', 'book_edit', 'anvil_rename', 'blocks'];
  const STEP_NAMES = ['package', 'keys', 'records', 'chains', 'inclusion', 'checkpoints', 'mojang', 'annex'];
  const STEP_KO = ['패키지', '키', '레코드', '체인', '포함 증명', '체크포인트', 'Mojang 서명', '공개 값·교차 확인'];
  const VERDICT_KO = {VALID: '유효', INVALID: '무효', UNPINNED: '키 미고정'};
  const enc = new TextEncoder();
  const CTX_RECORD = enc.encode('mcvps-audit/1/record');
  const CTX_CKPT = enc.encode('mcvps-audit/1/checkpoint');
  const CTX_COSIG = enc.encode('mcvps-audit/1/cosig');

  // ------------------------------------------------------------ bytes
  function hex(b) { let s = ''; for (const x of b) s += x.toString(16).padStart(2, '0'); return s; }
  function fromHex(s) { const b = new Uint8Array(s.length / 2); for (let i = 0; i < b.length; i++) b[i] = parseInt(s.substr(2 * i, 2), 16); return b; }
  function concat(...parts) {
    let n = 0; for (const p of parts) n += p.length;
    const out = new Uint8Array(n); let i = 0;
    for (const p of parts) { out.set(p, i); i += p.length; }
    return out;
  }
  function same(a, b) { if (a.length !== b.length) return false; for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false; return true; }
  const HASH = {sha1: 'SHA-1', sha256: 'SHA-256', sha384: 'SHA-384', sha512: 'SHA-512'};
  async function digest(name, data) { return new Uint8Array(await crypto.subtle.digest(HASH[name], data)); }
  const sha256 = data => digest('sha256', data);
  function b64enc(b) { let s = ''; for (let i = 0; i < b.length; i += 0x8000) s += String.fromCharCode.apply(null, b.subarray(i, i + 0x8000)); return btoa(s); }
  /** Strict RFC 4648 base64 with padding; null when anything is off. */
  function b64dec(s, size) {
    if (typeof s !== 'string' || s.length % 4 || !RE_B64.test(s)) return null;
    let bin;
    try { bin = atob(s); } catch (_) { return null; }
    const b = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) b[i] = bin.charCodeAt(i);
    if (b64enc(b) !== s || (size !== undefined && b.length !== size)) return null;
    return b;
  }
  function intBe(v, size) {
    let x = BigInt.asUintN(size * 8, BigInt(v));
    const out = new Uint8Array(size);
    for (let i = size - 1; i >= 0; i--) { out[i] = Number(x & 0xffn); x >>= 8n; }
    return out;
  }
  const latin1 = b => { let s = ''; for (let i = 0; i < b.length; i += 0x8000) s += String.fromCharCode.apply(null, b.subarray(i, i + 0x8000)); return s; };

  // ------------------------------------------------------------ strict JSON and JCS (docs/audit-log.md 1.1)
  class Bad extends Error {}
  function parseText(s) {
    let i = 0, depth = 0;
    const syntax = () => new Bad('JSON 문법 오류');
    const ws = () => { while (i < s.length && (s[i] === ' ' || s[i] === '\t' || s[i] === '\n' || s[i] === '\r')) i++; };
    const NUM = /-?(?:0|[1-9][0-9]*)(\.[0-9]+)?([eE][-+]?[0-9]+)?/y;
    const ESC = {'"': '"', '\\': '\\', '/': '/', b: '\b', f: '\f', n: '\n', r: '\r', t: '\t'};
    function string() {
      i++;
      let out = '', start = i;
      for (;;) {
        if (i >= s.length) throw syntax();
        const c = s.charCodeAt(i);
        if (c === 0x22) { out += s.slice(start, i); i++; return out; }
        if (c === 0x5c) {
          out += s.slice(start, i);
          const e = s[i + 1];
          if (e !== undefined && Object.prototype.hasOwnProperty.call(ESC, e)) { out += ESC[e]; i += 2; }
          else if (e === 'u' && /^[0-9a-fA-F]{4}$/.test(s.slice(i + 2, i + 6))) { out += String.fromCharCode(parseInt(s.slice(i + 2, i + 6), 16)); i += 6; }
          else throw syntax();
          start = i;
          continue;
        }
        if (c < 0x20) throw syntax();
        i++;
      }
    }
    function value() {
      ws();
      const c = s[i];
      if (c === '{') {
        i++;
        if (++depth > 900) throw syntax();
        const pairs = [];
        ws();
        if (s[i] === '}') { i++; depth--; return close(pairs); }
        for (;;) {
          ws();
          if (s[i] !== '"') throw syntax();
          const k = string();
          ws();
          if (s[i] !== ':') throw syntax();
          i++;
          pairs.push([k, value()]);
          ws();
          if (s[i] === ',') { i++; continue; }
          if (s[i] === '}') { i++; depth--; return close(pairs); }
          throw syntax();
        }
      }
      if (c === '[') {
        i++;
        if (++depth > 900) throw syntax();
        const out = [];
        ws();
        if (s[i] === ']') { i++; depth--; return out; }
        for (;;) {
          out.push(value());
          ws();
          if (s[i] === ',') { i++; continue; }
          if (s[i] === ']') { i++; depth--; return out; }
          throw syntax();
        }
      }
      if (c === '"') return string();
      if (s.startsWith('NaN', i) || s.startsWith('Infinity', i) || s.startsWith('-Infinity', i)) throw new Bad('허용되지 않는 값');
      if (c === '-' || (c >= '0' && c <= '9')) {
        NUM.lastIndex = i;
        const m = NUM.exec(s);
        if (!m) throw syntax();
        if (m[1] !== undefined || m[2] !== undefined) throw new Bad('정수가 아닌 숫자');
        i += m[0].length;
        return Number(m[0]);
      }
      if (s.startsWith('true', i)) { i += 4; return true; }
      if (s.startsWith('false', i)) { i += 5; return false; }
      if (s.startsWith('null', i)) { i += 4; return null; }
      throw syntax();
    }
    function close(pairs) {
      const m = new Map();
      for (const [k, v] of pairs) {
        if (m.has(k)) throw new Bad('중복 키');
        m.set(k, v);
      }
      return m;
    }
    const v = value();
    ws();
    if (i !== s.length) throw syntax();
    return v;
  }
  function wellFormed(s) {
    for (let i = 0; i < s.length; i++) {
      const c = s.charCodeAt(i);
      if (c >= 0xd800 && c <= 0xdbff) {
        const d = s.charCodeAt(i + 1);
        if (!(d >= 0xdc00 && d <= 0xdfff)) return false;
        i++;
      } else if (c >= 0xdc00 && c <= 0xdfff) return false;
    }
    return true;
  }
  function post(v, depth) {
    if (depth > MAX_DEPTH) throw new Bad('JSON 문법 오류');
    if (v === null || v === true || v === false) return;
    if (typeof v === 'number') { if (!(Math.abs(v) <= SAFE)) throw new Bad('정수 범위 초과'); return; }
    if (typeof v === 'string') { if (!wellFormed(v)) throw new Bad('짝 없는 서로게이트'); return; }
    if (Array.isArray(v)) { for (const x of v) post(x, depth + 1); return; }
    for (const [k, x] of v) {
      if (!/^[\x20-\x7e]*$/.test(k) || k.includes('"') || k.includes('\\')) throw new Bad('키는 출력 가능한 ASCII만');
      post(x, depth + 1);
    }
  }
  function plain(v) {
    if (v instanceof Map) { const o = Object.create(null); for (const [k, x] of v) o[k] = plain(x); return o; }
    if (Array.isArray(v)) return v.map(plain);
    return v;
  }
  /** JSON restricted to the JCS subset: no floats, |n| <= 2^53-1, no lone surrogates, no duplicate keys. */
  function parseJson(bytes) {
    let text;
    try { text = new TextDecoder('utf-8', {fatal: true, ignoreBOM: true}).decode(bytes); }
    catch (_) { throw new Bad('UTF-8이 아님'); }
    const tree = parseText(text);
    post(tree, 0);
    return plain(tree);
  }
  const SHORT = {8: '\\b', 9: '\\t', 10: '\\n', 12: '\\f', 13: '\\r', 34: '\\"', 92: '\\\\'};
  function jstr(s) {
    let out = '"';
    for (let i = 0; i < s.length; i++) {
      const c = s.charCodeAt(i);
      if (SHORT[c]) out += SHORT[c];
      else if (c < 0x20) out += '\\u' + c.toString(16).padStart(4, '0');
      else out += s[i];
    }
    return out + '"';
  }
  function jenc(v) {
    if (v === null) return 'null';
    if (v === true) return 'true';
    if (v === false) return 'false';
    if (typeof v === 'number') return String(v);
    if (typeof v === 'string') return jstr(v);
    if (Array.isArray(v)) return '[' + v.map(jenc).join(',') + ']';
    return '{' + Object.keys(v).sort().map(k => jstr(k) + ':' + jenc(v[k])).join(',') + '}';
  }
  /** Canonical bytes of a value that parseJson accepted (or that holds the same types). */
  const jcs = v => enc.encode(jenc(v));
  async function objHash(obj) {
    const body = {};
    for (const k of Object.keys(obj)) if (k !== 'hash' && k !== 'sig' && k !== 'cosigs') body[k] = obj[k];
    return hex(await sha256(jcs(body)));
  }

  const isObj = v => v !== null && typeof v === 'object' && !Array.isArray(v);
  const isInt = (v, lo = 0, hi = SAFE) => typeof v === 'number' && Number.isInteger(v) && v >= lo && v <= hi;
  const isStr = v => typeof v === 'string';
  const matches = (rx, v) => typeof v === 'string' && rx.test(v);
  function exact(v, keys) {
    if (!isObj(v)) return false;
    const have = Object.keys(v);
    return have.length === keys.length && keys.every(k => k in v);
  }
  const get = (o, k) => (k in o ? o[k] : null);   // Python's dict.get on a parsed object

  function fmtMs(ms) {
    const iso = new Date(ms).toISOString();
    return ms % 1000 ? iso : iso.slice(0, 19) + 'Z';
  }
  const dayOf = ms => new Date(ms).toISOString().slice(0, 10);

  // ------------------------------------------------------------ Ed25519 (RFC 8032 5.1): WebCrypto, pure-JS fallback
  const P = 2n ** 255n - 19n;
  const L = 2n ** 252n + 27742317777372353535851937790883648493n;
  const mod = (a, m = P) => { const r = a % m; return r < 0n ? r + m : r; };
  function pw(b, e, m = P) { let r = 1n; b = mod(b, m); while (e > 0n) { if (e & 1n) r = r * b % m; b = b * b % m; e >>= 1n; } return r; }
  const D = mod(-121665n * pw(121666n, P - 2n));
  const SQRT_M1 = pw(2n, (P - 1n) / 4n);
  function edAdd(a, b) {
    const [x1, y1, z1, t1] = a, [x2, y2, z2, t2] = b;
    const A = mod((y1 - x1) * (y2 - x2)), B = mod((y1 + x1) * (y2 + x2)), C = mod(2n * t1 * t2 * D), DD = mod(2n * z1 * z2);
    const E = B - A, F = DD - C, G = DD + C, H = B + A;
    return [mod(E * F), mod(G * H), mod(F * G), mod(E * H)];
  }
  function edMul(s, pt) {
    let q = [0n, 1n, 1n, 0n];
    while (s > 0n) { if (s & 1n) q = edAdd(q, pt); pt = edAdd(pt, pt); s >>= 1n; }
    return q;
  }
  function edX(y, sign) {
    if (y >= P) return null;
    const x2 = mod((y * y - 1n) * pw(D * y * y + 1n, P - 2n));
    if (x2 === 0n) return sign ? null : 0n;
    let x = pw(x2, (P + 3n) / 8n);
    if (mod(x * x - x2)) x = mod(x * SQRT_M1);
    if (mod(x * x - x2)) return null;
    if (Number(x & 1n) !== sign) x = P - x;
    return x;
  }
  const leInt = b => { let n = 0n; for (let i = b.length - 1; i >= 0; i--) n = (n << 8n) | BigInt(b[i]); return n; };
  function edDecode(b) {
    let y = leInt(b);
    const sign = Number(y >> 255n);
    y &= (1n << 255n) - 1n;
    const x = edX(y, sign);
    return x === null ? null : [x, y, 1n, mod(x * y)];
  }
  const GY = mod(4n * pw(5n, P - 2n));
  const GX = edX(GY, 0);
  const BASE = [GX, GY, 1n, mod(GX * GY)];
  let edMode = null;            // 'webcrypto' or 'js', decided on first use (or forced by the caller)
  const edKeys = new Map();
  async function edSupported() {
    try {
      const pub = fromHex('d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a');
      const sig = fromHex('e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b');
      const key = await crypto.subtle.importKey('raw', pub, {name: 'Ed25519'}, false, ['verify']);
      return await crypto.subtle.verify({name: 'Ed25519'}, key, sig, new Uint8Array(0));
    } catch (_) { return false; }
  }
  /** Rejects S >= L and non-canonical encodings of A and R (y >= p, x = 0 with the sign bit), like verify.py. */
  async function edVerify(pub, msg, sig) {
    if (!pub || !sig || pub.length !== 32 || sig.length !== 64) return false;
    const A = edDecode(pub), R = edDecode(sig.subarray(0, 32)), s = leInt(sig.subarray(32));
    if (A === null || R === null || s >= L) return false;
    if (edMode === null) edMode = (await edSupported()) ? 'webcrypto' : 'js';
    if (edMode === 'webcrypto') {
      const id = hex(pub);
      let key = edKeys.get(id);
      if (!key) {
        try { key = await crypto.subtle.importKey('raw', pub, {name: 'Ed25519'}, false, ['verify']); }
        catch (_) { return false; }
        edKeys.set(id, key);
      }
      try { return await crypto.subtle.verify({name: 'Ed25519'}, key, sig, msg); } catch (_) { return false; }
    }
    const k = mod(leInt(await digest('sha512', concat(sig.subarray(0, 32), pub, msg))), L);
    const lhs = edMul(s, BASE), rhs = edAdd(R, edMul(k, A));
    return mod(lhs[0] * rhs[2] - rhs[0] * lhs[2]) === 0n && mod(lhs[1] * rhs[2] - rhs[1] * lhs[2]) === 0n;
  }
  const sigMsg = (ctx, hashHex) => concat(ctx, new Uint8Array([0]), fromHex(hashHex));

  // ------------------------------------------------------------ Merkle (RFC 9162 2.1)
  const leaf = h => sha256(concat(new Uint8Array([0]), h));
  const node = (a, b) => sha256(concat(new Uint8Array([1]), a, b));
  /** RFC 9162 2.1.3.2: the root the path leads to, or null when the path does not fit (index, size). */
  async function merkleRootFromPath(index, size, recHash, path) {
    if (index >= size) return null;
    let fn = BigInt(index), sn = BigInt(size - 1), r = await leaf(recHash);
    for (const p of path) {
      if (sn === 0n) return null;
      if ((fn & 1n) || fn === sn) {
        r = await node(p, r);
        if (!(fn & 1n)) while (!(fn & 1n) && fn !== 0n) { fn >>= 1n; sn >>= 1n; }
      } else r = await node(r, p);
      fn >>= 1n;
      sn >>= 1n;
    }
    return sn === 0n ? r : null;
  }

  // ------------------------------------------------------------ DER, X.509, RSA, ECDSA, RFC 3161
  class DerError extends Error {}
  function derAt(b, i, end = b.length) {
    if (i + 2 > end) throw new DerError();
    const tag = b[i];
    let n = b[i + 1], j = i + 2;
    if ((tag & 0x1f) === 0x1f) throw new DerError();
    if (n & 0x80) {
      const k = n & 0x7f;
      if (k < 1 || k > 4 || j + k > end) throw new DerError();
      n = 0;
      for (let x = 0; x < k; x++) n = n * 256 + b[j + x];
      j += k;
    }
    if (j + n > end) throw new DerError();
    return [tag, i, j, j + n];
  }
  function derKids(b, nd) {
    const out = [];
    let i = nd[2];
    while (i < nd[3]) { const kid = derAt(b, i, nd[3]); out.push(kid); i = kid[3]; }
    return out;
  }
  function derTop(b, tag = 0x30) {
    const nd = derAt(b, 0);
    if (nd[0] !== tag || nd[3] !== b.length) throw new DerError();
    return nd;
  }
  function need(nd, tag) { if (!nd || nd[0] !== tag) throw new DerError(); return nd; }
  function derBig(b, nd) {
    need(nd, 0x02);
    let n = 0n;
    for (let i = nd[2]; i < nd[3]; i++) n = (n << 8n) | BigInt(b[i]);
    if (nd[3] > nd[2] && b[nd[2]] & 0x80) n -= 1n << BigInt(8 * (nd[3] - nd[2]));
    return n;
  }
  function derOid(b, nd) {
    need(nd, 0x06);
    const vals = [];
    let v = 0;
    for (let i = nd[2]; i < nd[3]; i++) { v = v * 128 + (b[i] & 0x7f); if (!(b[i] & 0x80)) { vals.push(v); v = 0; } }
    if (!vals.length) throw new DerError();
    const a = Math.min(Math.floor(vals[0] / 40), 2);
    return [a, vals[0] - 40 * a, ...vals.slice(1)].join('.');
  }
  const derRaw = (b, nd) => b.slice(nd[1], nd[3]);
  const derBody = (b, nd) => b.slice(nd[2], nd[3]);
  function utcMs(y, mo, d, h, mi, s) {
    if (mo < 1 || mo > 12 || y < 1) throw new DerError();
    const t = new Date(0);
    t.setUTCFullYear(y, mo - 1, d);
    t.setUTCHours(h, mi, s, 0);
    return t.getTime();
  }
  function derTime(b, nd) {
    const s = latin1(derBody(b, nd));
    let m;
    if (nd[0] === 0x17) {
      m = /^(\d\d)(\d\d)(\d\d)(\d\d)(\d\d)(\d\d)Z$/.exec(s);
      if (!m) throw new DerError();
      const y = +m[1];
      return utcMs(y + (y < 50 ? 2000 : 1900), +m[2], +m[3], +m[4], +m[5], +m[6]);
    }
    if (nd[0] === 0x18) {
      m = /^(\d{4})(\d\d)(\d\d)(\d\d)(\d\d)(\d\d)(?:\.(\d{1,9}))?Z$/.exec(s);
      if (!m) throw new DerError();
      return utcMs(+m[1], +m[2], +m[3], +m[4], +m[5], +m[6]) + +((m[7] || '0').padEnd(3, '0').slice(0, 3));
    }
    throw new DerError();
  }
  const OID_HASH = {'1.3.14.3.2.26': 'sha1', '2.16.840.1.101.3.4.2.1': 'sha256', '2.16.840.1.101.3.4.2.2': 'sha384', '2.16.840.1.101.3.4.2.3': 'sha512'};
  const OID_SIG = {'1.2.840.113549.1.1.5': ['rsa', 'sha1'], '1.2.840.113549.1.1.11': ['rsa', 'sha256'], '1.2.840.113549.1.1.12': ['rsa', 'sha384'],
    '1.2.840.113549.1.1.13': ['rsa', 'sha512'], '1.2.840.10045.4.3.2': ['ec', 'sha256'], '1.2.840.10045.4.3.3': ['ec', 'sha384'],
    '1.2.840.10045.4.3.4': ['ec', 'sha512'], '1.2.840.113549.1.1.1': ['rsa', null], '1.2.840.10045.2.1': ['ec', null]};
  const OID_EKU_TIMESTAMP = '1.3.6.1.5.5.7.3.8';
  const OID_TSTINFO = '1.2.840.113549.1.9.16.1.4';
  /** SubjectPublicKeyInfo: {kind: 'rsa'|'ec', spki}; EC only on P-384. */
  function parseSpki(b, nd) {
    const top = derKids(b, need(nd, 0x30));
    if (top.length !== 2) throw new DerError();
    const [alg, bits] = top;
    const algKids = derKids(b, need(alg, 0x30));
    const kind = derOid(b, algKids[0]);
    need(bits, 0x03);
    if (b[bits[2]] !== 0) throw new DerError();
    const key = b.slice(bits[2] + 1, bits[3]);
    if (kind === '1.2.840.113549.1.1.1') {
      const ne = derKids(key, derTop(key));
      if (ne.length !== 2) throw new DerError();
      if (derBig(key, ne[0]) <= 0n || derBig(key, ne[1]) <= 0n) throw new DerError();
      return {kind: 'rsa', spki: derRaw(b, nd)};
    }
    if (kind === '1.2.840.10045.2.1') {
      if (algKids.length !== 2 || derOid(b, algKids[1]) !== '1.3.132.0.34' || key.length !== 97 || key[0] !== 4) throw new DerError();
      return {kind: 'ec', spki: derRaw(b, nd)};
    }
    throw new DerError();
  }
  function spkiFromDer(blob) {
    if (!(blob instanceof Uint8Array)) throw new DerError();
    return parseSpki(blob, derTop(blob));
  }
  const DIGEST_NAMES = ['sha1', 'sha256', 'sha384', 'sha512'];
  async function rsaVerify(key, hashName, data, sig) {
    try {
      const k = await crypto.subtle.importKey('spki', key.spki, {name: 'RSASSA-PKCS1-v1_5', hash: HASH[hashName]}, false, ['verify']);
      return await crypto.subtle.verify({name: 'RSASSA-PKCS1-v1_5'}, k, sig, data);
    } catch (_) { return false; }
  }
  async function ecdsaVerify(key, hashName, data, sigDer) {
    let raw;
    try {
      const rs = derKids(sigDer, derTop(sigDer));
      if (rs.length !== 2) return false;
      raw = new Uint8Array(96);
      for (let n = 0; n < 2; n++) {
        const v = derBig(sigDer, rs[n]);
        if (v <= 0n || v >= 1n << 384n) return false;
        raw.set(fromHex(v.toString(16).padStart(96, '0')), 48 * n);
      }
    } catch (_) { return false; }
    try {
      const k = await crypto.subtle.importKey('spki', key.spki, {name: 'ECDSA', namedCurve: 'P-384'}, false, ['verify']);
      return await crypto.subtle.verify({name: 'ECDSA', hash: HASH[hashName]}, k, raw, data);
    } catch (_) { return false; }
  }
  /** algOid: a signature algorithm, or a key algorithm with digestHash naming the hash. */
  async function sigVerify(key, algOid, digestHash, data, sig) {
    const [kind, h] = OID_SIG[algOid] || [null, null];
    const hashName = h || digestHash;
    if (kind === null || kind !== key.kind || !DIGEST_NAMES.includes(hashName)) return false;
    return kind === 'rsa' ? rsaVerify(key, hashName, data, sig) : ecdsaVerify(key, hashName, data, sig);
  }
  function parseCert(blob) {
    const b = blob;
    const top = derKids(b, derTop(b));
    if (top.length !== 3) throw new DerError();
    const [tbs, alg, sig] = top;
    const t = derKids(b, need(tbs, 0x30));
    const i = t[0][0] === 0xa0 ? 1 : 0;
    const validity = derKids(b, need(t[i + 3], 0x30));
    need(sig, 0x03);
    const cert = {der: b, tbs: derRaw(b, tbs), sigAlg: derOid(b, derKids(b, alg)[0]), sig: b.slice(sig[2] + 1, sig[3]),
      serial: derBig(b, t[i]), issuer: derRaw(b, need(t[i + 2], 0x30)), subject: derRaw(b, need(t[i + 4], 0x30)),
      notBefore: derTime(b, validity[0]), notAfter: derTime(b, validity[1]), key: parseSpki(b, t[i + 5]), eku: null, ekuCritical: false, ski: null};
    for (const nd of t.slice(i + 6)) {
      if (nd[0] !== 0xa3) continue;
      for (const ext of derKids(b, need(derKids(b, nd)[0], 0x30))) {
        const e = derKids(b, ext);
        const name = derOid(b, e[0]);
        const critical = e.length === 3 && same(derBody(b, e[1]), new Uint8Array([0xff]));
        const value = derBody(b, need(e[e.length - 1], 0x04));
        if (name === '2.5.29.37') {
          cert.eku = derKids(value, derTop(value)).map(x => derOid(value, x));
          cert.ekuCritical = critical;
        } else if (name === '2.5.29.14') cert.ski = derBody(value, derTop(value, 0x04));
      }
    }
    return cert;
  }
  /** The first certificate of a PEM file, or the bytes themselves when they are DER. */
  function pemOrDer(blob) {
    const s = latin1(blob);
    if (!s.replace(/^[ \t\n\r\x0b\x0c]+/, '').startsWith('-----BEGIN')) return blob;
    const m = /-----BEGIN CERTIFICATE-----([A-Za-z0-9+/= \t\n\r\x0b\x0c]+)-----END CERTIFICATE-----/.exec(s);
    if (!m) throw new DerError();
    const body = m[1].replace(/[ \t\n\r\x0b\x0c]+/g, '');
    if (!RE_B64.test(body) || body.length % 4) throw new DerError();
    const bin = atob(body);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }
  function eqBytes(a, b) { return a instanceof Uint8Array && b instanceof Uint8Array && same(a, b); }
  /** RFC 3161 TimeStampResp check. Returns [problem or null, genTime ms or null]. */
  async function checkToken(b, wantHashHex, ca, extraCerts) {
    let econtent, certs, sid, digestAlg, attrsNode, sigAlg, signature, attrs, imprintAlg, imprintHash, genTime, messageDigest, candidates, want, ess, signedAttrs;
    try {
      const resp = derKids(b, derTop(b));
      const status = derBig(b, derKids(b, need(resp[0], 0x30))[0]);
      if ((status !== 0n && status !== 1n) || resp.length < 2) return ['TSA가 거절한 응답', null];
      const ci = derKids(b, need(resp[1], 0x30));
      if (derOid(b, ci[0]) !== '1.2.840.113549.1.7.2') return ['지원하지 않는 형식', null];
      const sd = derKids(b, need(derKids(b, need(ci[1], 0xa0))[0], 0x30));
      const encap = derKids(b, need(sd[2], 0x30));
      if (derOid(b, encap[0]) !== OID_TSTINFO) return ['지원하지 않는 형식', null];
      econtent = derBody(b, need(derKids(b, need(encap[1], 0xa0))[0], 0x04));
      certs = [];
      for (const n of sd.slice(3)) if (n[0] === 0xa0) for (const c of derKids(b, n)) certs.push(derRaw(b, c));
      const signers = derKids(b, need(sd[sd.length - 1], 0x31));
      if (signers.length !== 1) return ['지원하지 않는 형식', null];
      const si = derKids(b, need(signers[0], 0x30));
      sid = si[1];
      digestAlg = OID_HASH[derOid(b, derKids(b, need(si[2], 0x30))[0])] || null;
      if (si[3][0] !== 0xa0 || digestAlg === null) return ['지원하지 않는 형식', null];
      attrsNode = si[3];
      sigAlg = derOid(b, derKids(b, need(si[4], 0x30))[0]);
      signature = derBody(b, need(si[5], 0x04));
      attrs = new Map();
      for (const a of derKids(b, attrsNode)) {
        const ak = derKids(b, need(a, 0x30));
        attrs.set(derOid(b, ak[0]), derKids(b, need(ak[1], 0x31)));
      }
      const tst = derKids(econtent, derTop(econtent));
      const imprint = derKids(econtent, need(tst[2], 0x30));
      imprintAlg = OID_HASH[derOid(econtent, derKids(econtent, need(imprint[0], 0x30))[0])] || null;
      imprintHash = derBody(econtent, need(imprint[1], 0x04));
      genTime = derTime(econtent, need(tst[4], 0x18));
      const contentType = attrs.get('1.2.840.113549.1.9.3');
      const dg = attrs.get('1.2.840.113549.1.9.4');
      if (!contentType || !contentType.length || derOid(b, contentType[0]) !== OID_TSTINFO || !dg || !dg.length) return ['지원하지 않는 형식', null];
      messageDigest = derBody(b, need(dg[0], 0x04));
      candidates = [];
      for (const c of certs.concat(extraCerts)) {
        try { candidates.push(parseCert(c)); } catch (_) { return ['파일을 읽지 못함 (DER)', null]; }
      }
      if (sid[0] === 0x30) {
        const is = derKids(b, sid);
        if (is.length !== 2) throw new DerError();
        want = ['is', derRaw(b, need(is[0], 0x30)), derBig(b, is[1])];
      } else if (sid[0] === 0x80) want = ['ski', derBody(b, sid)];
      else return ['지원하지 않는 형식', null];
      ess = null;
      if (attrs.has('1.2.840.113549.1.9.16.2.47')) {
        const v2 = derKids(b, need(derKids(b, need(attrs.get('1.2.840.113549.1.9.16.2.47')[0], 0x30))[0], 0x30));
        let first = derKids(b, need(v2[0], 0x30));
        let essHash = 'sha256';
        if (first[0][0] === 0x30) {
          essHash = OID_HASH[derOid(b, derKids(b, first[0])[0])] || null;
          first = first.slice(1);
        }
        ess = [essHash, derBody(b, need(first[0], 0x04))];
      } else if (attrs.has('1.2.840.113549.1.9.16.2.12')) {
        const v1 = derKids(b, need(derKids(b, need(attrs.get('1.2.840.113549.1.9.16.2.12')[0], 0x30))[0], 0x30));
        ess = ['sha1', derBody(b, need(derKids(b, need(v1[0], 0x30))[0], 0x04))];
      }
      signedAttrs = concat(new Uint8Array([0x31]), b.slice(attrsNode[1] + 1, attrsNode[3]));
    } catch (_) {
      return ['파일을 읽지 못함 (DER)', null];
    }
    if (imprintAlg !== 'sha256' || !same(imprintHash, fromHex(wantHashHex))) return ['다이제스트가 체크포인트 해시와 다름', genTime];
    if (!same(await digest(digestAlg, econtent), messageDigest)) return ['메시지 다이제스트 불일치', genTime];
    let signer = null;
    for (const c of candidates) {
      if ((want[0] === 'is' && same(c.issuer, want[1]) && c.serial === want[2]) || (want[0] === 'ski' && eqBytes(c.ski, want[1]))) { signer = c; break; }
    }
    if (signer === null) return ['서명 인증서를 찾지 못함', genTime];
    if (ess === null || !DIGEST_NAMES.includes(ess[0]) || !same(await digest(ess[0], signer.der), ess[1])) return ['서명 인증서 속성 불일치', genTime];
    if (!(await sigVerify(signer.key, sigAlg, digestAlg, signedAttrs, signature))) return ['TSA 서명 불일치', genTime];
    if (!same(signer.issuer, ca.subject) || !(await sigVerify(ca.key, signer.sigAlg, null, signer.tbs, signer.sig))) return ['TSA 인증서가 고정된 CA에서 발급되지 않음', genTime];
    if (!signer.eku || !signer.eku.includes(OID_EKU_TIMESTAMP) || !signer.ekuCritical) return ['TSA 인증서 용도(timeStamping)가 아님', genTime];
    if (!(signer.notBefore <= genTime && genTime <= signer.notAfter && ca.notBefore <= genTime && genTime <= ca.notAfter)) return ['genTime이 인증서 유효 기간 밖', genTime];
    return [null, genTime];
  }

  // ------------------------------------------------------------ schema checks (each returns a problem or null)
  function actorOk(a) {
    if (a === null) return true;
    return exact(a, ['kind', 'uuid', 'name']) && ACTOR_KINDS.includes(a.kind) && (a.uuid === null || matches(RE_UUID, a.uuid)) && (a.name === null || isStr(a.name));
  }
  function recordProblem(r) {
    if (!exact(r, ['obj', 'v', 'stream', 'boot', 'seq', 'ts', 'event', 'key_id', 'prev', 'actor', 'conn', 'data', 'commits', 'hash', 'sig'])) return '스키마: 필드 목록이 다름';
    const checks = [
      ['obj', () => r.obj === 'rec'], ['v', () => r.v === 1], ['stream', () => matches(RE_STREAM, r.stream)], ['boot', () => matches(RE_UUID7, r.boot)],
      ['seq', () => isInt(r.seq)], ['ts', () => isInt(r.ts)], ['event', () => matches(RE_EVENT, r.event)], ['key_id', () => matches(RE_KEY_ID, r.key_id)],
      ['prev', () => matches(RE_HEX64, r.prev)], ['actor', () => actorOk(r.actor)], ['conn', () => r.conn === null || matches(RE_UUID7, r.conn)],
      ['data', () => isObj(r.data)], ['commits', () => isObj(r.commits) && Object.keys(r.commits).every(k => matches(RE_FIELD, k) && matches(RE_HEX64, r.commits[k]))],
      ['hash', () => matches(RE_HEX64, r.hash)], ['sig', () => b64dec(r.sig, 64) !== null]];
    for (const [name, ok] of checks) if (!ok()) return '스키마: ' + name;
    return null;
  }
  function proofOk(p) {
    return exact(p, ['stream', 'boot', 'seq', 'ckpt', 'index', 'size', 'path']) && matches(RE_STREAM, p.stream) && matches(RE_UUID7, p.boot)
      && isInt(p.seq) && isInt(p.ckpt) && isInt(p.index) && isInt(p.size) && Array.isArray(p.path) && p.path.every(x => matches(RE_HEX64, x));
  }
  function ckptProblem(c) {
    if (!exact(c, ['obj', 'v', 'id', 'ts', 'prev', 'key_id', 'streams', 'hash', 'sig', 'cosigs'])) return '스키마: 필드 목록이 다름';
    const checks = [
      ['obj', () => c.obj === 'ckpt'], ['v', () => c.v === 1], ['id', () => isInt(c.id)], ['ts', () => isInt(c.ts)], ['prev', () => matches(RE_HEX64, c.prev)],
      ['key_id', () => matches(RE_KEY_ID, c.key_id)],
      ['streams', () => Array.isArray(c.streams) && c.streams.every(e => exact(e, ['stream', 'boot', 'from', 'to', 'last', 'root']) && matches(RE_STREAM, e.stream)
        && matches(RE_UUID7, e.boot) && isInt(e.from) && isInt(e.to) && matches(RE_HEX64, e.last) && matches(RE_HEX64, e.root))],
      ['hash', () => matches(RE_HEX64, c.hash)], ['sig', () => b64dec(c.sig, 64) !== null],
      ['cosigs', () => Array.isArray(c.cosigs) && c.cosigs.every(w => exact(w, ['obj', 'v', 'ckpt', 'ckpt_hash', 'ts', 'key_id', 'hash', 'sig']) && w.obj === 'cosig'
        && w.v === 1 && isInt(w.ckpt) && matches(RE_HEX64, w.ckpt_hash) && isInt(w.ts) && matches(RE_KEY_ID, w.key_id) && matches(RE_HEX64, w.hash)
        && b64dec(w.sig, 64) !== null)]];
    for (const [name, ok] of checks) if (!ok()) return '스키마: ' + name;
    return null;
  }
  async function registryProblem(reg) {
    if (!exact(reg, ['obj', 'v', 'serial', 'prev', 'keys'])) return '키 목록 스키마: 필드 목록이 다름';
    if (reg.obj !== 'keys' || reg.v !== 1) return '키 목록 스키마: obj/v';
    if (!isInt(reg.serial, 1) || !matches(RE_HEX64, reg.prev) || (reg.serial === 1 && reg.prev !== ZERO)) return '키 목록 스키마: serial/prev';
    if (!Array.isArray(reg.keys)) return '키 목록 스키마: keys';
    let last = null;
    for (const k of reg.keys) {
      if (!exact(k, ['key_id', 'principal', 'role', 'alg', 'pub', 'not_before', 'not_after', 'revoked'])) return '키 목록 스키마: 키 필드 목록이 다름';
      const rv = k.revoked;
      const ok = matches(RE_KEY_ID, k.key_id) && matches(RE_STREAM, k.principal) && ['stream', 'collector', 'witness'].includes(k.role) && k.alg === 'ed25519'
        && b64dec(k.pub, 32) !== null && isInt(k.not_before) && (k.not_after === null || isInt(k.not_after))
        && (rv === null || (exact(rv, ['at', 'compromised_since', 'reason']) && isInt(rv.at) && (rv.compromised_since === null || isInt(rv.compromised_since)) && isStr(rv.reason)));
      if (!ok) return '키 목록 스키마: ' + (isStr(k.key_id) ? k.key_id : '키');
      if (k.key_id !== k.principal + ':' + hex(await sha256(b64dec(k.pub))).slice(0, 16)) return `키 ${k.key_id}: 지문이 공개키와 다름`;
      if (last !== null && !(k.key_id > last)) return '키 목록이 key_id 순서가 아님';
      last = k.key_id;
    }
    return null;
  }
  const deq = (a, b) => jenc(a) === jenc(b);
  async function appendOnlyProblem(older, newer) {
    if (newer.serial !== older.serial + 1 || newer.prev !== hex(await sha256(jcs(older)))) return `키 목록 serial ${newer.serial}이 ${older.serial}과 이어지지 않음`;
    const keys = new Map(newer.keys.map(k => [k.key_id, k]));
    for (const k of older.keys) {
      const n = keys.get(k.key_id);
      if (!n || ['principal', 'role', 'alg', 'pub', 'not_before'].some(f => n[f] !== k[f])
          || (k.not_after !== null && n.not_after !== k.not_after) || (k.revoked !== null && !deq(n.revoked, k.revoked))) {
        return `키 목록 serial ${newer.serial}이 ${k.key_id} 키를 바꿈`;
      }
    }
    return null;
  }
  function manifestProblem(m) {
    if (!exact(m, ['obj', 'v', 'created_ts', 'title', 'selection', 'streams', 'checkpoints', 'tsa', 'keys_sha256', 'files'])) return 'manifest 스키마: 필드 목록이 다름';
    const sel = m.selection, flt = isObj(sel) ? (sel.filter === undefined ? null : sel.filter) : null;
    const ranges = v => Array.isArray(v) && v.every(x => Array.isArray(x) && x.length === 2 && isInt(x[0]) && isInt(x[1]));
    const checks = [
      ['obj', () => m.obj === 'bundle'], ['v', () => m.v === 1], ['created_ts', () => isInt(m.created_ts)], ['title', () => isStr(m.title)],
      ['selection', () => exact(sel, ['mode', 'from_ts', 'to_ts', 'streams', 'filter', 'disclose']) && ['full', 'filtered'].includes(sel.mode)
        && isInt(sel.from_ts) && isInt(sel.to_ts) && Array.isArray(sel.streams) && sel.streams.every(s => matches(RE_STREAM, s))
        && Array.isArray(sel.disclose) && sel.disclose.every(s => matches(RE_FIELD, s))],
      ['selection.filter', () => exact(flt, ['conn', 'actor', 'events']) && (flt.conn === null || matches(RE_UUID, flt.conn))
        && (flt.actor === null || matches(RE_UUID, flt.actor)) && (flt.events === null || (Array.isArray(flt.events) && flt.events.every(e => matches(RE_EVENT, e))))],
      ['streams', () => Array.isArray(m.streams) && m.streams.every(s => exact(s, ['stream', 'boot', 'from_seq', 'to_seq', 'revealed', 'withheld'])
        && matches(RE_STREAM, s.stream) && matches(RE_UUID7, s.boot) && isInt(s.from_seq) && isInt(s.to_seq) && ranges(s.revealed) && ranges(s.withheld))],
      ['checkpoints', () => exact(m.checkpoints, ['from', 'to']) && isInt(m.checkpoints.from) && isInt(m.checkpoints.to)],
      ['tsa', () => Array.isArray(m.tsa) && m.tsa.every(x => isInt(x))],
      ['keys_sha256', () => matches(RE_HEX64, m.keys_sha256)],
      ['files', () => Array.isArray(m.files) && m.files.every(f => exact(f, ['name', 'sha256', 'size']) && isStr(f.name) && matches(RE_HEX64, f.sha256) && isInt(f.size))]];
    for (const [name, ok] of checks) if (!ok()) return 'manifest 스키마: ' + name;
    return null;
  }
  /** [objects, problem]: every line is JCS + LF. */
  function readJsonl(name, b) {
    if (!b.length) return [[], null];
    if (b[b.length - 1] !== 0x0a) return [null, name + ': 마지막 줄바꿈 없음'];
    const out = [];
    let start = 0, n = 0;
    for (let i = 0; i < b.length; i++) {
      if (b[i] !== 0x0a) continue;
      const line = b.subarray(start, i);
      start = i + 1;
      n++;
      if (!line.length) return [null, `${name} ${n}번째 줄: 빈 줄`];
      let v;
      try { v = parseJson(line); } catch (e) { if (e instanceof Bad) return [null, `${name} ${n}번째 줄: ${e.message}`]; throw e; }
      if (!same(jcs(v), line)) return [null, `${name} ${n}번째 줄: JCS 형식이 아님`];
      out.push(v);
    }
    return [out, null];
  }
  /** [object, problem]: a JSON file that must be JCS + LF. */
  function readDoc(name, b) {
    let v;
    try { v = parseJson(b); } catch (e) { if (e instanceof Bad) return [null, `${name}: ${e.message}`]; throw e; }
    if (!same(concat(jcs(v), new Uint8Array([0x0a])), b)) return [null, name + ': JCS 형식이 아님'];
    return [v, null];
  }

  // ------------------------------------------------------------ zip (stored or deflate, no zip64)
  const CRC = (() => { const t = new Uint32Array(256); for (let n = 0; n < 256; n++) { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; t[n] = c >>> 0; } return t; })();
  function crc32(b) { let c = 0xffffffff; for (let i = 0; i < b.length; i++) c = CRC[(c ^ b[i]) & 0xff] ^ (c >>> 8); return (c ^ 0xffffffff) >>> 0; }
  const u16 = (b, i) => b[i] | (b[i + 1] << 8);
  const u32 = (b, i) => (b[i] | (b[i + 1] << 8) | (b[i + 2] << 16)) + b[i + 3] * 0x1000000;
  class ZipError extends Error {}
  /** Central directory entries, like Python's zipfile reads them. */
  function zipEntries(data) {
    const n = data.length;
    let at = -1;
    if (n >= 22 && u32(data, n - 22) === 0x06054b50 && data[n - 2] === 0 && data[n - 1] === 0) at = n - 22;
    else {
      for (let i = n - 22; i >= Math.max(0, n - 65536 - 22); i--) if (u32(data, i) === 0x06054b50) { at = i; break; }
    }
    if (at < 0 || at + 22 > n) throw new ZipError();
    if (at >= 20 && u32(data, at - 20) === 0x07064b50) throw new ZipError();   // zip64: not used by bundles
    const sizeCd = u32(data, at + 12), offsetCd = u32(data, at + 16);
    const concatOff = at - sizeCd - offsetCd;
    const startDir = offsetCd + concatOff;
    if (startDir < 0) throw new ZipError();
    const cd = data.subarray(startDir, startDir + sizeCd);
    const out = [];
    let total = 0;
    while (total < sizeCd) {
      if (total + 46 > cd.length || u32(cd, total) !== 0x02014b50) throw new ZipError();
      const flags = u16(cd, total + 8), method = u16(cd, total + 10), crc = u32(cd, total + 16), csize = u32(cd, total + 20), usize = u32(cd, total + 24);
      const nl = u16(cd, total + 28), xl = u16(cd, total + 30), kl = u16(cd, total + 32), offset = u32(cd, total + 42);
      const raw = cd.slice(total + 46, total + 46 + nl);
      let name;
      if (flags & 0x800) name = new TextDecoder('utf-8', {fatal: true}).decode(raw);
      else name = raw.every(x => x < 0x80) ? latin1(raw) : null;
      if (name !== null && name.includes('\0')) name = name.slice(0, name.indexOf('\0'));
      out.push({name, raw, flags, method, crc, csize, usize, offset: offset + concatOff});
      total += 46 + nl + xl + kl;
    }
    return out;
  }
  async function zipRead(data, e) {
    const h = e.offset;
    if (h < 0 || h + 30 > data.length || u32(data, h) !== 0x04034b50) throw new ZipError();
    const nl = u16(data, h + 26), xl = u16(data, h + 28);
    if (!same(data.subarray(h + 30, h + 30 + nl), e.raw)) throw new ZipError();
    const start = h + 30 + nl + xl;
    if (start + e.csize > data.length) throw new ZipError();
    const comp = data.subarray(start, start + e.csize);
    let out;
    if (e.method === 0) out = comp.slice(0, e.usize);
    else {
      const reader = new Blob([comp]).stream().pipeThrough(new DecompressionStream('deflate-raw')).getReader();
      const parts = [];
      let got = 0;
      for (;;) {
        const {done, value} = await reader.read();
        if (done) break;
        parts.push(value);
        got += value.length;
        if (got > e.usize) { reader.cancel().catch(() => {}); break; }
      }
      out = concat(...parts).slice(0, e.usize);
    }
    if (crc32(out) !== e.crc) throw new ZipError();
    return out;
  }

  // ------------------------------------------------------------ the verifier
  class Step {
    constructor(n) { this.n = n; this.status = null; this.detail = ''; this.notes = []; this.problems = []; this.warnings = []; }
    out() {
      let status = this.status, detail = this.detail, notes = this.warnings.concat(this.notes);
      const more = list => list.length > 1 ? ` (외 ${list.length - 1}건)` : '';
      if (this.problems.length) { status = 'FAIL'; detail = this.problems[0] + more(this.problems); }
      else if (this.warnings.length && status !== 'SKIP') { status = 'WARN'; detail = this.warnings[0] + more(this.warnings); notes = this.warnings.slice(1).concat(this.notes); }
      return {step: this.n, name: STEP_NAMES[this.n - 1], title: STEP_KO[this.n - 1], status, detail, problems: this.problems, notes};
    }
  }
  const label = r => `${r.stream}/${r.boot}/${r.seq}`;
  function addProblem(step, row, n, text) {
    row.problems.push(`${n}단계: ${text}`);
    step.problems.push(`${row.record}: ${text}`);
  }
  async function defaultFetch(url) {
    const headers = url.startsWith(DOH_URL.split('?')[0]) ? {Accept: 'application/dns-json'} : {};
    const reply = await fetch(url, {headers, cache: 'no-store', credentials: 'omit', referrerPolicy: 'no-referrer'});
    if (!reply.ok) throw new Error('HTTP ' + reply.status);
    return new Uint8Array(await reply.arrayBuffer());
  }
  /** The fingerprint in a DNS-over-HTTPS JSON answer for _audit-keys.noteblock.kr, or null. */
  function txtPin(answer) {
    if (!isObj(answer)) throw new Error('not an object');
    const list = answer.Answer || [];
    if (!Array.isArray(list)) throw new Error('not a list');
    for (const a of list) {
      if (!isObj(a)) throw new Error('not an object');
      if (a.type !== 16 || typeof a.data !== 'string') continue;
      const parts = [...a.data.matchAll(/"((?:[^"\\]|\\.)*)"/g)].map(x => x[1]).join('');
      const m = /^v=mcvps-audit1 keys=([0-9a-f]{64})$/.exec(parts || a.data);
      if (m) return m[1];
    }
    return null;
  }
  const utf8 = b => new TextDecoder('utf-8', {fatal: true}).decode(b);

  /** Every step of docs/audit-log.md 7.3 on the bytes of a .ztbundle.zip. options: keysSha256 [hex], registries
      [Uint8Array], online, fetch(url) -> Uint8Array, tsaCa (Uint8Array, a root other than FreeTSA's: tests), ed25519
      ('webcrypto' | 'js', to force one). Returns the report, the same object verify.py --json prints. */
  async function verifyBundle(data, options = {}) {
    const o = Object.assign({keysSha256: [], registries: [], online: false, fetch: null, tsaCa: null}, options);
    if (o.ed25519) edMode = o.ed25519;
    const fetchBytes = o.fetch || defaultFetch;
    const steps = [1, 2, 3, 4, 5, 6, 7, 8].map(n => new Step(n));
    const report = {verdict: null, bundle_id: null, keys_sha256: null, first_fail: null, steps: [], records: []};
    const finish = () => {
      report.steps = steps.map(s => s.out());
      const fails = report.steps.filter(s => s.status === 'FAIL').map(s => s.step);
      report.first_fail = fails.length ? fails[0] : null;
      report.verdict = fails.length ? 'INVALID' : (report.steps[1].status === 'PASS' ? 'VALID' : 'UNPINNED');
      return report;
    };
    const skip = (nums, why) => { for (const n of nums) { const s = steps[n - 1]; if (s.status === null && !s.problems.length) { s.status = 'SKIP'; s.detail = why; } } };

    const s1 = steps[0];
    const pkg = await packageStep(data, s1, report);
    if (pkg === null) { skip([2, 3, 4, 5, 6, 7, 8], '1단계 실패로 건너뜀'); return finish(); }
    const {files, manifest} = pkg;

    const [records, recFileProblem] = readJsonl('records.jsonl', files.get('records.jsonl'));
    const [proofs, proofFileProblem] = readJsonl('proofs.jsonl', files.get('proofs.jsonl'));
    const [ckpts, ckFileRead] = readJsonl('checkpoints.jsonl', files.get('checkpoints.jsonl'));
    let ckFileProblem = ckFileRead, ckOk = ckpts !== null;
    if (ckOk) {
      for (let i = 0; i < ckpts.length; i++) {
        const p = ckptProblem(ckpts[i]);
        if (p) { ckFileProblem = `checkpoints.jsonl ${i + 1}번째 줄: ${p}`; ckOk = false; break; }
      }
    }
    const ckById = new Map();
    if (ckOk) for (const c of ckpts) ckById.set(c.id, c);

    const keys = await registryStep(files, manifest, steps[1], report, o, fetchBytes);

    const cosigInfo = new Map();
    if (ckOk && keys !== null) for (const c of ckpts) cosigInfo.set(c, await cosigCheck(c, keys));
    const rescueTs = id => {
      const c = ckById.get(id);
      const valid = c !== undefined && cosigInfo.has(c) ? cosigInfo.get(c)[1] : [];
      return valid.length ? Math.min(...valid) : null;
    };

    const s3 = steps[2];
    const rows = [];
    let recOk = records !== null;
    if (records === null) s3.problems.push(recFileProblem);
    else {
      const byIndex = proofs !== null && proofs.length === records.length ? proofs : null;
      for (let i = 0; i < records.length; i++) {
        const r = records[i];
        const problem = recordProblem(r);
        const row = {record: problem ? `records.jsonl ${i + 1}번째 줄` : label(r), event: isObj(r) && isStr(r.event) ? r.event : null, status: 'PASS', problems: []};
        rows.push(row);
        if (problem) { recOk = false; addProblem(s3, row, 3, problem); continue; }
        if (jcs(r).length > MAX_RECORD) addProblem(s3, row, 3, '1 MiB 초과');
        if (await objHash(r) !== r.hash) addProblem(s3, row, 3, '해시 불일치');
        if (keys === null) continue;
        let rescue = null;
        if (byIndex !== null && isObj(byIndex[i]) && isInt(byIndex[i].ckpt)) rescue = rescueTs(byIndex[i].ckpt);
        const kp = keyCheck(keys, r.key_id, r.ts, 'stream', r.stream, rescue);
        if (kp) addProblem(s3, row, 3, kp);
        const k = keys.get(r.key_id);
        if (k && k.role === 'stream' && k.principal === r.stream) {
          if (!(await edVerify(b64dec(k.pub), sigMsg(CTX_RECORD, r.hash), b64dec(r.sig)))) addProblem(s3, row, 3, '서명 불일치');
        }
      }
      if (keys === null && !s3.problems.length) { s3.status = 'SKIP'; s3.detail = '키 목록을 쓸 수 없어 건너뜀'; }
      else if (!s3.problems.length) { s3.status = 'PASS'; s3.detail = `레코드 ${records.length}개: 형식, 해시, 키, 서명 확인`; }
    }
    report.records = rows;

    if (recOk) chainsStep(records, rows, manifest, steps[3]);
    else skip([4], '레코드를 읽지 못해 건너뜀');

    const s5 = steps[4];
    if (!recOk) skip([5], '레코드를 읽지 못해 건너뜀');
    else if (proofs === null) s5.problems.push(proofFileProblem);
    else if (!ckOk) skip([5], '체크포인트를 읽지 못해 건너뜀');
    else await inclusionStep(records, rows, proofs, ckById, s5);

    const s6 = steps[5];
    if (!ckOk) s6.problems.push(ckFileProblem);
    else if (keys === null) skip([6], '키 목록을 쓸 수 없어 건너뜀');
    else await checkpointStep(ckpts, manifest, keys, cosigInfo, files, s6, o, fetchBytes);

    const good = recOk ? records : [];
    if (recOk) await mojangStep(good, files, steps[6]);
    else skip([7], '레코드를 읽지 못해 건너뜀');
    if (recOk) await annexStep(good, rows, files, manifest, steps[7]);
    else skip([8], '레코드를 읽지 못해 건너뜀');
    for (const row of rows) row.status = row.problems.length ? 'FAIL' : 'PASS';
    return finish();
  }

  async function packageStep(data, s1, report) {
    let entries;
    try { entries = zipEntries(data); } catch (_) { s1.problems.push('zip 파일이 아님'); return null; }
    const seen = new Map();
    for (const e of entries) {
      if (e.name === null) s1.problems.push('UTF-8 표시 없는 비ASCII 이름');
      else if (e.flags & 0x1) s1.problems.push('암호화된 항목: ' + e.name);
      else if (e.method !== 0 && e.method !== 8) s1.problems.push('지원하지 않는 압축 방식: ' + e.name);
      else if (seen.has(e.name)) s1.problems.push('중복 항목: ' + e.name);
      else { seen.set(e.name, e); continue; }
      return null;
    }
    if (!seen.has('manifest.json')) { s1.problems.push('manifest.json 없음'); return null; }
    const read = async name => { try { return await zipRead(data, seen.get(name)); } catch (_) { return null; } };
    const raw = await read('manifest.json');
    if (raw === null) { s1.problems.push('압축 해제 실패: manifest.json'); return null; }
    let [manifest, problem] = readDoc('manifest.json', raw);
    problem = problem || manifestProblem(manifest);
    if (problem) { s1.problems.push(problem); return null; }
    report.bundle_id = hex(await sha256(jcs(manifest)));
    const names = manifest.files.map(f => f.name);
    for (let i = 0; i < names.length; i++) {
      const name = names[i];
      if (!RE_FILE.test(name)) s1.problems.push('허용되지 않는 파일 이름: ' + name);
      else if (i && name === names[i - 1]) s1.problems.push('파일 목록에 중복: ' + name);
      else if (i && !(name > names[i - 1])) s1.problems.push('파일 목록이 이름 순서가 아님');
      else continue;
      return null;
    }
    for (const name of REQUIRED) if (!names.includes(name)) { s1.problems.push('필수 파일 없음: ' + name); return null; }
    const files = new Map();
    for (const f of manifest.files) {
      const name = f.name;
      if (!seen.has(name)) { s1.problems.push('파일 없음: ' + name); return null; }
      if (seen.get(name).usize !== f.size) { s1.problems.push('크기 불일치: ' + name); return null; }
      const body = await read(name);
      if (body === null) { s1.problems.push('압축 해제 실패: ' + name); return null; }
      if (body.length !== f.size) { s1.problems.push('크기 불일치: ' + name); return null; }
      if (hex(await sha256(body)) !== f.sha256) { s1.problems.push('SHA-256 불일치: ' + name); return null; }
      files.set(name, body);
    }
    for (const e of entries) if (e.name !== 'manifest.json' && !files.has(e.name)) { s1.problems.push('목록에 없는 항목: ' + e.name); return null; }
    const tsr = names.filter(n => n.endsWith('.tsr')).map(n => Number(n.slice(4, -4))).sort((a, b) => a - b);
    if (jenc(manifest.tsa) !== jenc(tsr)) { s1.problems.push('manifest tsa와 tsa/*.tsr 파일이 다름'); return null; }
    if (tsr.length && (!files.has('tsa/freetsa-cacert.pem') || !files.has('tsa/freetsa-tsa.crt'))) { s1.problems.push('TSA 인증서 파일 없음'); return null; }
    s1.status = 'PASS';
    s1.detail = `파일 ${files.size}개: 크기와 SHA-256 일치`;
    s1.notes.push('bundle_id ' + report.bundle_id);
    s1.notes.push('제목: ' + manifest.title);
    return {files, manifest};
  }

  async function registryStep(files, manifest, s2, report, o, fetchBytes) {
    let [reg, problem] = readDoc('keys.json', files.get('keys.json'));
    problem = problem || await registryProblem(reg);
    if (problem) { s2.problems.push(problem); return null; }
    const fpOf = async r => hex(await sha256(jcs(r)));
    const fp = await fpOf(reg);
    report.keys_sha256 = fp;
    s2.notes.push(`번들의 키 목록 지문 ${fp} (serial ${reg.serial}, 키 ${reg.keys.length}개)`);
    if (manifest.keys_sha256 !== fp) s2.problems.push('manifest의 keys_sha256이 keys.json과 다름');
    const pins = [], material = new Map([[fp, reg]]);
    for (const h of o.keysSha256) pins.push(['지정한 지문', h.toLowerCase()]);
    for (const blob of o.registries) {
      let other;
      try { other = parseJson(blob); } catch (e) { if (!(e instanceof Bad)) throw e; s2.problems.push('지정한 키 목록: ' + e.message); continue; }
      const bad = await registryProblem(other);
      if (bad) { s2.problems.push('지정한 키 목록: ' + bad); continue; }
      const h = await fpOf(other);
      material.set(h, other);
      pins.push(['지정한 키 목록', h]);
    }
    if (o.online) {
      let pin = null;
      try { pin = txtPin(JSON.parse(new TextDecoder().decode(await fetchBytes(DOH_URL)))); }
      catch (_) { pin = null; s2.warnings.push('DNS TXT를 가져오지 못함'); }
      if (pin) {
        pins.push(['DNS TXT', pin]);
        let url = FILES_URL + 'keys.json';
        for (let n = 0; n < 1000; n++) {
          let other;
          try { other = parseJson(await fetchBytes(url)); } catch (_) { s2.warnings.push('공개 키 목록을 가져오지 못함: ' + url); break; }
          if (await registryProblem(other)) { s2.warnings.push('공개 키 목록이 올바르지 않음: ' + url); break; }
          const h = await fpOf(other);
          if (!material.has(h)) material.set(h, other);
          if (h === fp || other.serial === 1 || material.has(other.prev)) break;
          url = FILES_URL + `keys/${other.prev}.json`;
        }
      }
    }
    let best = null;
    for (const [source, pin] of pins) {
      let cur = pin, linked = false;
      for (let n = 0; n < 100000; n++) {
        if (cur === fp) { linked = true; break; }
        const newer = material.get(cur);
        if (!newer || newer.serial === 1 || !material.has(newer.prev)) break;
        const bad = await appendOnlyProblem(material.get(newer.prev), newer);
        if (bad) { s2.problems.push(bad); break; }
        cur = newer.prev;
      }
      s2.notes.push(`고정값 ${pin} (${source}): ${linked ? '연결됨' : '연결 안 됨'}`);
      if (linked && (best === null || material.get(pin).serial > best.serial)) best = material.has(pin) ? material.get(pin) : reg;
    }
    if (!pins.length) s2.warnings.push(`고정값 없음: 키 목록 지문 ${fp}를 따로 받은 값(DNS TXT, 공개 저장소, 직접 전달)과 비교하세요`);
    else if (best === null) s2.problems.push('키 목록이 고정값과 연결되지 않음');
    if (best === null) best = reg;
    else if (best !== reg) s2.notes.push(`검증에 쓴 키 목록: serial ${best.serial}`);
    if (!s2.problems.length && !s2.warnings.length) { s2.status = 'PASS'; s2.detail = '키 목록 지문이 고정값과 연결됨'; }
    return new Map(best.keys.map(k => [k.key_id, k]));
  }

  const cutOf = rv => (rv.compromised_since !== null ? rv.compromised_since : rv.at);
  function keyCheck(keys, keyId, ts, role, principal, rescue) {
    const k = keys.get(keyId);
    if (!k) return '키 없음 ' + keyId;
    if (k.role !== role) return `키 역할이 ${role} 아님`;
    if (principal !== null && k.principal !== principal) return '키 주체가 스트림과 다름';
    if (ts < k.not_before || (k.not_after !== null && ts >= k.not_after)) return '키 유효 기간 밖의 서명';
    if (k.revoked !== null) {
      const cut = cutOf(k.revoked);
      if (!(rescue !== null && rescue < cut)) return '폐기된 키로 서명됨';   // section 8: the record's own ts does not count
    }
    return null;
  }
  /** [problems, valid cosig ts list, ignored count] for one schema-valid checkpoint. */
  async function cosigCheck(c, keys) {
    const problems = [], valid = [];
    let ignored = 0;
    for (const w of c.cosigs) {
      const k = keys.get(w.key_id);
      if (w.ckpt !== c.id || w.ckpt_hash !== c.hash) problems.push('공동 서명이 다른 체크포인트를 가리킴');
      else if (await objHash(w) !== w.hash) problems.push('공동 서명 해시 불일치');
      else if (!k) problems.push('공동 서명 키 없음 ' + w.key_id);
      else if (k.role !== 'witness') problems.push('공동 서명 키 역할이 witness 아님');
      else if (w.ts < k.not_before || (k.not_after !== null && w.ts >= k.not_after)) problems.push('공동 서명 키 유효 기간 밖');
      else if (k.revoked !== null && w.ts >= cutOf(k.revoked)) ignored++;
      else if (!(await edVerify(b64dec(k.pub), sigMsg(CTX_COSIG, w.hash), b64dec(w.sig)))) problems.push('공동 서명 불일치');
      else valid.push(w.ts);
    }
    return [problems, valid, ignored];
  }

  const cmpKey = (a, b) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : a[1] < b[1] ? -1 : a[1] > b[1] ? 1 : (a[2] || 0) - (b[2] || 0));
  function chainsStep(records, rows, manifest, s4) {
    const key = r => [r.stream, r.boot, r.seq];
    for (let i = 1; i < records.length; i++) {
      const c = cmpKey(key(records[i]), key(records[i - 1]));
      if (c === 0) addProblem(s4, rows[i], 4, '중복 레코드');
      else if (c < 0) addProblem(s4, rows[i], 4, '정렬 순서가 틀림');
    }
    const groups = new Map();
    records.forEach((r, i) => {
      const g = r.stream + '\n' + r.boot;
      if (!groups.has(g)) groups.set(g, []);
      groups.get(g).push(i);
    });
    for (const list of groups.values()) {
      const idx = list.slice().sort((a, b) => records[a].seq - records[b].seq);
      let prev = null;
      for (const i of idx) {
        const r = records[i];
        if (r.seq === 0 && r.event !== 'boot') addProblem(s4, rows[i], 4, 'seq 0인데 boot 이벤트가 아님');
        if (r.seq === 0 && r.prev !== ZERO) addProblem(s4, rows[i], 4, 'seq 0의 prev가 0이 아님');
        if (r.seq !== 0 && r.event === 'boot') addProblem(s4, rows[i], 4, 'boot 이벤트가 seq 0이 아님');
        if (prev !== null && r.seq === prev.seq + 1 && r.prev !== prev.hash) addProblem(s4, rows[i], 4, 'prev가 앞 레코드의 해시와 다름');
        if (prev !== null && r.ts < prev.ts) addProblem(s4, rows[i], 4, 'ts가 앞 레코드보다 이름');
        prev = r;
      }
    }
    const listed = new Set();
    manifest.streams.forEach((e, i) => {
      const gid = e.stream + '\n' + e.boot;
      const name = `manifest ${e.stream}/${e.boot}`;
      const before = i ? manifest.streams[i - 1] : null;
      if (listed.has(gid) || (before && cmpKey([e.stream, e.boot], [before.stream, before.boot]) < 0)) {
        s4.problems.push(name + ': 스트림 목록이 정렬되지 않았거나 중복');
        return;
      }
      listed.add(gid);
      const cover = [];
      let last = e.from_seq - 1, bad = e.from_seq > e.to_seq;
      for (const [kind, lst] of [['revealed', e.revealed], ['withheld', e.withheld]]) {
        lst.forEach(([a, b], j) => {
          if (a > b || (j && a <= lst[j - 1][1] + 1)) bad = true;
          cover.push([a, b, kind]);
        });
      }
      cover.sort((x, y) => x[0] - y[0] || x[1] - y[1] || (x[2] < y[2] ? -1 : x[2] > y[2] ? 1 : 0));
      for (const [a, b] of cover) { if (a !== last + 1) bad = true; last = b; }
      if (bad || last !== e.to_seq) { s4.problems.push(name + ': revealed와 withheld가 범위를 정확히 덮지 않음'); return; }
      if (manifest.selection.mode === 'full' && e.withheld.length) s4.problems.push(name + ': full 모드인데 withheld가 있음');
      const present = new Map();
      for (const i2 of groups.get(gid) || []) present.set(records[i2].seq, i2);
      const seqs = [...present.keys()].sort((a, b) => a - b);
      const inside = new Set();
      let missing = 0, shown = 0;
      const lower = x => { let lo = 0, hi = seqs.length; while (lo < hi) { const mid = (lo + hi) >> 1; if (seqs[mid] < x) lo = mid + 1; else hi = mid; } return lo; };
      for (const [a, b] of e.revealed) {
        const have = seqs.slice(lower(a), lower(b + 1));
        for (const s of have) inside.add(s);
        let cursor = a;
        for (const p of have.concat([b + 1])) {
          if (p > cursor) {
            for (let seq = cursor; seq < Math.min(p, cursor + 100 - shown); seq++) { s4.problems.push(`${name}: revealed seq ${seq}의 레코드가 없음`); shown++; }
            missing += p - cursor;
          }
          cursor = p + 1;
        }
      }
      if (missing > shown) s4.problems.push(`${name}: revealed seq ${missing - shown}개가 더 없음`);
      for (const seq of seqs) if (!inside.has(seq)) addProblem(s4, rows[present.get(seq)], 4, 'manifest의 revealed 범위 밖');
    });
    for (const [gid, idx] of groups) {
      if (!listed.has(gid)) for (const i of idx.slice().sort((a, b) => records[a].seq - records[b].seq)) addProblem(s4, rows[i], 4, 'manifest에 없는 스트림/부트');
    }
    if (!s4.problems.length) { s4.status = 'PASS'; s4.detail = `스트림·부트 ${manifest.streams.length}개: 순서, prev 연결, ts, manifest 범위 확인`; }
  }

  async function inclusionStep(records, rows, proofs, ckById, s5) {
    if (proofs.length !== records.length) { s5.problems.push(`증명 수(${proofs.length})가 레코드 수(${records.length})와 다름`); return; }
    for (let i = 0; i < records.length; i++) {
      const r = records[i], p = proofs[i], row = rows[i];
      if (!proofOk(p)) { addProblem(s5, row, 5, '증명 스키마'); continue; }
      if (p.stream !== r.stream || p.boot !== r.boot || p.seq !== r.seq) { addProblem(s5, row, 5, '증명이 다른 레코드를 가리킴'); continue; }
      const c = ckById.get(p.ckpt);
      if (c === undefined) { addProblem(s5, row, 5, `체크포인트 #${p.ckpt}이 번들에 없음`); continue; }
      const entry = c.streams.find(e => e.stream === r.stream && e.boot === r.boot);
      if (!entry) { addProblem(s5, row, 5, `체크포인트 #${p.ckpt}에 이 부트 항목이 없음`); continue; }
      if (!(entry.from <= r.seq && r.seq <= entry.to)) { addProblem(s5, row, 5, `체크포인트 #${p.ckpt} 범위 밖`); continue; }
      if (p.index !== r.seq - entry.from || p.size !== entry.to - entry.from + 1) { addProblem(s5, row, 5, 'index/size 불일치'); continue; }
      const root = await merkleRootFromPath(p.index, p.size, fromHex(r.hash), p.path.map(fromHex));
      if (root === null || hex(root) !== entry.root) { addProblem(s5, row, 5, '머클 증명 실패'); continue; }
      if (r.seq === entry.to && entry.last !== r.hash) addProblem(s5, row, 5, '체크포인트 last가 해시와 다름');
    }
    if (!s5.problems.length) { s5.status = 'PASS'; s5.detail = `레코드 ${records.length}개 모두 체크포인트 머클 루트에 포함`; }
  }

  async function checkpointStep(ckpts, manifest, keys, cosigInfo, files, s6, o, fetchBytes) {
    const want = [];
    for (let n = manifest.checkpoints.from; n <= manifest.checkpoints.to; n++) want.push(n);
    if (jenc(ckpts.map(c => c.id)) !== jenc(want)) s6.problems.push(`체크포인트 번호가 manifest 범위 #${manifest.checkpoints.from}–#${manifest.checkpoints.to}와 다름`);
    const lastTo = new Map();
    let ignored = 0;
    for (let i = 0; i < ckpts.length; i++) {
      const c = ckpts[i];
      const name = `체크포인트 #${c.id}`;
      if (await objHash(c) !== c.hash) s6.problems.push(name + ': 해시 불일치');
      const [cosProblems, valid, ign] = cosigInfo.get(c);
      ignored += ign;
      for (const p of cosProblems) s6.problems.push(`${name}: ${p}`);
      const kp = keyCheck(keys, c.key_id, c.ts, 'collector', null, valid.length ? Math.min(...valid) : null);
      if (kp) s6.problems.push(`${name}: ${kp}`);
      const k = keys.get(c.key_id);
      if (k && k.role === 'collector') {
        if (!(await edVerify(b64dec(k.pub), sigMsg(CTX_CKPT, c.hash), b64dec(c.sig)))) s6.problems.push(name + ': 서명 불일치');
      }
      if (!valid.length) s6.problems.push(name + ': 유효한 공동 서명 없음');
      const ids = c.streams.map(e => [e.stream, e.boot]);
      if (ids.some((id, j) => j && !(cmpKey(id, ids[j - 1]) > 0))) s6.problems.push(name + ': 항목 정렬이 틀림');
      if (c.streams.some(e => e.from > e.to)) s6.problems.push(name + ': 항목 범위 오류');
      if (i === 0) {
        if (c.id === 0 && c.prev !== ZERO) s6.problems.push(name + ': prev가 0이 아님');
      } else {
        if (c.prev !== ckpts[i - 1].hash) s6.problems.push(`${name}: prev가 #${ckpts[i - 1].id}의 해시와 다름`);
        if (c.ts <= ckpts[i - 1].ts) s6.problems.push(name + ': ts가 증가하지 않음');
      }
      for (const e of c.streams) {
        const gid = e.stream + '\n' + e.boot;
        if (lastTo.has(gid) && e.from !== lastTo.get(gid) + 1) s6.warnings.push(`${name}: ${e.stream}/${e.boot} 항목이 이어지지 않음 (from ${e.from}, 앞 항목 to ${lastTo.get(gid)})`);
        lastTo.set(gid, e.to);
      }
    }
    if (ignored) s6.notes.push(`폐기된 증인 키의 공동 서명 ${ignored}개는 세지 않음`);
    if (manifest.tsa.length) await tsaStep(ckpts, manifest, files, s6, o.tsaCa);
    else s6.notes.push('타임스탬프 없음');
    if (o.online) await onlineCheckpoints(ckpts, s6, fetchBytes);
    if (!s6.problems.length && !s6.warnings.length) {
      s6.status = 'PASS';
      s6.detail = ckpts.length ? `체크포인트 ${ckpts.length}개 (#${want[0]}–#${want[want.length - 1]}): 해시, 수집기 서명, 공동 서명, 연결 확인` : '체크포인트 없음';
    }
  }

  async function tsaStep(ckpts, manifest, files, s6, tsaCa) {
    let caDer, ca;
    try { caDer = pemOrDer(files.get('tsa/freetsa-cacert.pem')); ca = parseCert(caDer); }
    catch (_) { s6.problems.push('tsa/freetsa-cacert.pem을 읽지 못함'); return; }
    const pin = tsaCa ? hex(await sha256(pemOrDer(tsaCa))) : FREETSA_CA_SHA256;
    if (hex(await sha256(caDer)) !== pin) { s6.problems.push('tsa/freetsa-cacert.pem이 고정된 CA와 다름'); return; }
    let extra;
    try { extra = [pemOrDer(files.get('tsa/freetsa-tsa.crt'))]; } catch (_) { s6.problems.push('tsa/freetsa-tsa.crt를 읽지 못함'); return; }
    const byId = new Map(ckpts.map(c => [c.id, c]));
    for (const n of manifest.tsa) {
      const name = `타임스탬프 #${n}`;
      if (!byId.has(n)) { s6.problems.push(`${name}: 체크포인트 #${n}이 번들에 없음`); continue; }
      const [problem, gen] = await checkToken(files.get(`tsa/${n}.tsr`), byId.get(n).hash, ca, extra);
      if (problem) s6.problems.push(`${name}: ${problem}`);
      else {
        s6.notes.push(`${name}: genTime ${fmtMs(gen)}, 체크포인트 해시와 일치`);
        if (gen + 120000 < byId.get(n).ts) s6.warnings.push(`${name}: genTime이 체크포인트 ts보다 이름 (수집기 시계 확인)`);
      }
    }
  }

  async function onlineCheckpoints(ckpts, s6, fetchBytes) {
    const logs = new Map();
    let matched = 0;
    for (const c of ckpts) {
      const day = dayOf(c.ts);
      if (!logs.has(day)) {
        try {
          const ids = new Map();
          logs.set(day, ids);
          for (const line of utf8(await fetchBytes(FILES_URL + `log/${day}.jsonl`)).split(/\r\n|[\n\r\x0b\x0c\x1c\x1d\x1e\x85\u2028\u2029]/)) {
            if (line.trim()) {
              const v = JSON.parse(line);
              if (isObj(v) && Number.isInteger(v.id)) ids.set(v.id, v.hash === undefined ? null : v.hash);
            }
          }
        } catch (_) {
          logs.set(day, null);
          s6.warnings.push('공개 기록을 가져오지 못함: ' + day);
        }
      }
      const ids = logs.get(day);
      if (ids === null) continue;
      if (!ids.has(c.id)) s6.warnings.push(`체크포인트 #${c.id}: 공개 기록에 아직 없음`);
      else if (ids.get(c.id) !== c.hash) s6.problems.push(`체크포인트 #${c.id}: 공개 기록과 해시가 다름`);
      else matched++;
    }
    s6.notes.push(`공개 기록(files.noteblock.kr)과 일치하는 체크포인트 ${matched}개`);
  }

  const uuid16 = u => fromHex(u.replace(/-/g, ''));
  async function mojangStep(recs, files, s7) {
    const chats = recs.filter(r => r.event === 'chat' && get(r.data, 'mojang') !== null);
    if (!chats.length) { s7.status = 'SKIP'; s7.detail = 'Mojang 서명이 있는 채팅 없음'; return; }
    const incomplete = [];
    let checked = 0, certKeys = null;
    if (files.has('mojang/publickeys.json')) {
      try {
        const doc = parseJson(files.get('mojang/publickeys.json'));
        certKeys = [];
        for (const k of doc.playerCertificateKeys) certKeys.push(spkiFromDer(b64dec(k.publicKey)));
      } catch (_) { s7.problems.push('mojang/publickeys.json을 읽지 못함'); return; }
    }
    const sigs = new Map();
    if (files.has('mojang/sigs.jsonl')) {
      const [lines, problem] = readJsonl('mojang/sigs.jsonl', files.get('mojang/sigs.jsonl'));
      if (problem) { s7.problems.push(problem); return; }
      for (let i = 0; i < lines.length; i++) {
        const o = lines[i];
        const sig = exact(o, ['sha256', 'sig']) ? b64dec(o.sig) : null;
        if (sig === null || !matches(RE_HEX64, o.sha256) || hex(await sha256(sig)) !== o.sha256) { s7.problems.push(`mojang/sigs.jsonl ${i + 1}번째 줄: SHA-256 불일치`); return; }
        sigs.set(o.sha256, sig);
      }
    }
    const sessions = new Map(), bySession = new Map();
    for (const x of recs) {
      if (x.event === 'chat_session' && x.actor !== null && isStr(get(x.data, 'session'))) {
        const id = [x.stream, x.boot, x.actor.uuid, x.data.session].join('\n');
        if (!bySession.has(id)) bySession.set(id, x);
      }
    }
    for (const r of chats) {
      const name = label(r), mj = r.data.mojang, actor = r.actor;
      const salt = matches(RE_INT64, isObj(mj) ? mj.salt : null) ? BigInt(mj.salt) : null;
      if (!(exact(mj, ['session', 'index', 'salt', 'time_ms', 'signature', 'last_seen']) && matches(RE_UUID, mj.session)
          && isInt(mj.index, 0, 2 ** 31 - 1) && salt !== null && salt >= -(2n ** 63n) && salt < 2n ** 63n
          && isInt(mj.time_ms) && b64dec(mj.signature) !== null && Array.isArray(mj.last_seen)
          && mj.last_seen.every(x => matches(RE_HEX64, x)) && isStr(get(r.data, 'text'))
          && actor !== null && actor.kind === 'player' && actor.uuid !== null)) {
        s7.problems.push(name + ': mojang 스키마');
        continue;
      }
      const cs = bySession.get([r.stream, r.boot, actor.uuid, mj.session].join('\n'));
      if (!cs) { incomplete.push(name + ': chat_session 없음'); continue; }
      if (certKeys === null) { incomplete.push(name + ': mojang/publickeys.json 없음'); continue; }
      const sk = label(cs);
      if (!sessions.has(sk)) {
        const d = cs.data;
        const keyDer = b64dec(get(d, 'key')), keySig = b64dec(get(d, 'key_sig'));
        let sessionKey = null;
        try { sessionKey = keyDer !== null ? spkiFromDer(keyDer) : null; } catch (_) { sessionKey = null; }
        if (sessionKey === null || sessionKey.kind !== 'rsa' || keySig === null || !isInt(get(d, 'key_expires_ms'))) sessions.set(sk, [null, 'chat_session 스키마']);
        else {
          const signed = concat(uuid16(actor.uuid), intBe(d.key_expires_ms, 8), keyDer);
          let ok = false;
          for (const k of certKeys) if (k.kind === 'rsa' && await rsaVerify(k, 'sha1', signed, keySig)) { ok = true; break; }
          sessions.set(sk, ok ? [sessionKey, null] : [null, '세션 키가 Mojang 키로 서명되지 않음']);
        }
      }
      const [sessionKey, why] = sessions.get(sk);
      if (sessionKey === null) { s7.problems.push(`${name}: ${why}`); continue; }
      const missing = mj.last_seen.filter(h => !sigs.has(h));
      if (missing.length) { incomplete.push(`${name}: last_seen 서명 ${missing.length}개 없음`); continue; }
      const text = enc.encode(r.data.text);
      const msg = concat(intBe(1, 4), uuid16(actor.uuid), uuid16(mj.session), intBe(mj.index, 4), intBe(salt, 8),
        intBe(BigInt(mj.time_ms) / 1000n, 8), intBe(text.length, 4), text, intBe(mj.last_seen.length, 4), ...mj.last_seen.map(h => sigs.get(h)));
      if (!(await rsaVerify(sessionKey, 'sha256', msg, b64dec(mj.signature)))) { s7.problems.push(name + ': 채팅 서명 불일치'); continue; }
      checked++;
    }
    for (const x of incomplete) s7.warnings.push('불완전: ' + x);
    s7.notes.push(`Mojang 서명 확인된 채팅 ${checked}개 / ${chats.length}개`);
    if (!s7.problems.length && !incomplete.length) { s7.status = 'PASS'; s7.detail = `채팅 ${checked}개: 세션 키와 메시지 서명 확인`; }
  }

  async function annexStep(recs, rows, files, manifest, s8) {
    const byId = new Map(recs.map((r, i) => [[r.stream, r.boot, r.seq].join('\n'), [r, i]]));
    let disclosed = 0;
    if (files.has('annex.jsonl')) {
      let [lines, problem] = readJsonl('annex.jsonl', files.get('annex.jsonl'));
      if (problem) { s8.problems.push(problem); lines = []; }
      const seen = new Set();
      for (let n = 0; n < lines.length; n++) {
        const a = lines[n];
        const where = `annex.jsonl ${n + 1}번째 줄`;
        if (!(exact(a, ['obj', 'stream', 'boot', 'seq', 'field', 'salt', 'value']) && a.obj === 'annex' && matches(RE_STREAM, a.stream)
            && matches(RE_UUID7, a.boot) && isInt(a.seq) && matches(RE_FIELD, a.field) && matches(RE_SALT, a.salt) && isStr(a.value))) {
          s8.problems.push(where + ': 스키마');
          continue;
        }
        const ident = [a.stream, a.boot, a.seq].join('\n');
        if (!byId.has(ident)) { s8.problems.push(where + ': 번들에 없는 레코드'); continue; }
        const [r, i] = byId.get(ident);
        if (seen.has(ident + '\n' + a.field)) { addProblem(s8, rows[i], 8, '공개 값 중복 ' + a.field); continue; }
        seen.add(ident + '\n' + a.field);
        const pre = {obj: 'commit', field: a.field, salt: a.salt, value: a.value};
        if (get(r.commits, a.field) !== hex(await sha256(jcs(pre)))) { addProblem(s8, rows[i], 8, `공개 값이 커밋과 다름 (${a.field})`); continue; }
        disclosed++;
        s8.notes.push(`공개 값 ${label(r)} ${a.field} = ${a.value}`);
      }
    }
    const rules = crossChecks(recs, manifest);
    for (const [rule, counts, items] of rules) {
      s8.notes.push(`${rule}: 일치 ${counts.MATCH} · 없음 ${counts.MISSING} · 감사 안 함 ${counts['NOT-AUDITED']}`);
      s8.notes.push(...items);
    }
    const single = recs.filter(r => SINGLE_OBSERVER.includes(r.event) || (r.event === 'chat' && get(r.data, 'mojang') === null)).length;
    if (single) s8.notes.push(`출처 서버만 서명한 단일 관찰 기록 ${single}개`);
    if (!s8.problems.length) {
      if (disclosed || rules.length) { s8.status = 'PASS'; s8.detail = `공개 값 ${disclosed}개가 커밋과 일치, 교차 확인 규칙 ${rules.length}개`; }
      else { s8.status = 'SKIP'; s8.detail = '공개 값과 교차 확인 대상 없음'; }
    }
  }

  const isProxy = s => s.startsWith('velocity');
  const isP2pHost = s => s === 'instantp2p-host' || s.startsWith('instantp2p-host-');
  const isBackend = s => !isProxy(s) && !isP2pHost(s) && s !== 'auditd';
  const near = (a, b) => Math.abs(a.ts - b.ts) <= TOLERANCE_MS;
  /** docs/audit-log.md 6.8: [rule, counts, notes of the items that did not match]; never a FAIL. */
  function crossChecks(recs, manifest) {
    const present = new Set(manifest.streams.map(e => e.stream));
    const anyProxy = [...present].some(isProxy), anyHost = [...present].some(isP2pHost);
    const out = [];
    const rule = (name, items) => {
      const counts = {MATCH: 0, MISSING: 0, 'NOT-AUDITED': 0};
      const notes = [];
      for (const [result, text] of items) {
        counts[result]++;
        if (result !== 'MATCH') notes.push(`${name} ${result === 'MISSING' ? '없음' : '감사 안 함'}: ${text}`);
      }
      if (items.length) out.push([name, counts, notes]);
    };
    const by = new Map();
    const put = (k, v) => { if (!by.has(k)) by.set(k, []); by.get(k).push(v); };
    for (const r of recs) {
      if (r.event === 'server_connected' && isProxy(r.stream)) put('sc\n' + r.conn, r);
      else if (r.event === 'quit') put(['quit', r.stream, r.conn].join('\n'), r);
      else if (r.event === 'tunnel_open' && isP2pHost(r.stream) && isInt(get(r.data, 'proxied_port'))) put('tun\n' + r.data.proxied_port, r);
      if ((r.event === 'join' || r.event === 'quit') && r.actor !== null) put(['jq', r.stream, r.boot, r.actor.uuid].join('\n'), [r.seq, r.event]);
    }
    for (const [k, v] of by) if (k.startsWith('jq\n')) v.sort((a, b) => a[0] - b[0] || (a[1] < b[1] ? -1 : a[1] > b[1] ? 1 : 0));
    const quitOf = (stream, p) => (by.get(['quit', stream, p.conn].join('\n')) || []).some(q => near(p, q));
    const x1 = [];
    for (const r of recs) {
      if (isBackend(r.stream) && r.event === 'join' && r.conn !== null && anyProxy) {
        const ok = (by.get('sc\n' + r.conn) || []).some(p => get(p.data, 'to') === r.stream && near(p, r));
        x1.push([ok ? 'MATCH' : 'MISSING', `${label(r)} join (conn ${r.conn})`]);
      }
    }
    rule('X1', x1);
    const x2 = [];
    for (const r of recs) {
      const a = r.actor;
      if (!isBackend(r.stream) || r.event === 'join' || r.event === 'quit' || a === null || a.kind !== 'player' || a.uuid === null) continue;
      const events = by.get(['jq', r.stream, r.boot, a.uuid].join('\n')) || [];
      let lo = 0, hi = events.length;
      while (lo < hi) { const mid = (lo + hi) >> 1; if (events[mid][0] < r.seq) lo = mid + 1; else hi = mid; }
      const ok = lo > 0 && events[lo - 1][1] === 'join';
      x2.push([ok ? 'MATCH' : 'MISSING', `${label(r)} ${r.event}`]);
    }
    rule('X2', x2);
    const x3 = [];
    for (const p of recs) {
      const frm = get(p.data, 'from');
      if (isProxy(p.stream) && p.event === 'server_connected' && p.conn !== null && isStr(frm)) {
        if (NOT_AUDITED.includes(frm)) x3.push(['NOT-AUDITED', `${label(p)} (from ${frm})`]);
        else if (present.has(frm)) x3.push([quitOf(frm, p) ? 'MATCH' : 'MISSING', `${label(p)} (from ${frm})`]);
      }
    }
    rule('X3', x3);
    const x4 = [];
    for (const p of recs) {
      const last = get(p.data, 'last_server');
      if (isProxy(p.stream) && p.event === 'conn_close' && p.conn !== null && isStr(last)) {
        if (NOT_AUDITED.includes(last)) x4.push(['NOT-AUDITED', `${label(p)} (last_server ${last})`]);
        else if (present.has(last)) x4.push([quitOf(last, p) ? 'MATCH' : 'MISSING', `${label(p)} (last_server ${last})`]);
      }
    }
    rule('X4', x4);
    const x5 = [];
    for (const p of recs) {
      const port = get(p.data, 'remote_port');
      if (p.stream === 'velocity-p2p' && p.event === 'conn_open' && get(p.data, 'proxy_protocol') === true && isInt(port) && anyHost) {
        const ok = (by.get('tun\n' + port) || []).some(t => near(p, t));
        x5.push([ok ? 'MATCH' : 'MISSING', `${label(p)} (port ${port})`]);
      }
    }
    rule('X5', x5);
    return out;
  }

  /** Forces 'webcrypto' or 'js' Ed25519 (tests); null goes back to detecting WebCrypto support. */
  const useEd25519 = mode => { edMode = mode; };
  return {verifyBundle, useEd25519, parseJson, jcs, objHash, edVerify, merkleRootFromPath, sha256, hex, fromHex, b64dec, Bad,
    recordProblem, ckptProblem, registryProblem, txtPin, VERDICT_KO, CTX_RECORD, CTX_CKPT, CTX_COSIG, sigMsg};
})();

if (typeof module !== 'undefined' && module.exports) module.exports = AuditVerify;

// ------------------------------------------------------------ the page (/verify)
if (typeof document !== 'undefined' && document.getElementById('verify-form')) {
  (() => {
    const $ = id => document.getElementById(id);
    const {el} = Site;
    const MAX_BYTES = 512 * 1024 * 1024;
    const STATUS_KO = {PASS: '통과', FAIL: '실패', WARN: '경고', SKIP: '건너뜀'};
    const SAYS = {
      VALID: '실패한 단계가 없고, 키 목록이 따로 받은 지문과 이어져요.',
      UNPINNED: '번들 안의 키 목록으로는 모두 맞아요. 그 키 목록을 믿으려면 지문을 넣거나 온라인 확인을 켜고 다시 확인하세요.',
      INVALID: '실패한 단계가 있어요. 아래에서 첫 문제를 보세요.',
    };
    let file = null, report = null, busy = false;

    function pick(f) {
      file = f || null;
      $('picked').textContent = file ? `${file.name} (${file.size.toLocaleString('ko-KR')}바이트)` : '아직 고른 파일이 없어요.';
    }
    $('bundle').addEventListener('change', () => pick($('bundle').files[0]));
    const drop = $('drop');
    for (const name of ['dragenter', 'dragover']) drop.addEventListener(name, e => { e.preventDefault(); drop.classList.add('over'); });
    for (const name of ['dragleave', 'drop']) drop.addEventListener(name, () => drop.classList.remove('over'));
    drop.addEventListener('drop', e => {
      e.preventDefault();
      const f = e.dataTransfer && e.dataTransfer.files[0];
      if (f) pick(f);
    });

    function stepItem(s) {
      const li = el('li');
      li.append(el('span', STATUS_KO[s.status] || s.status, 'tag ' + s.status.toLowerCase()));
      const body = el('div');
      body.append(el('p', `${s.step}. ${s.title}`), el('p', s.detail, s.status === 'FAIL' ? 'bad' : s.status === 'WARN' ? 'warn' : 'sub'));
      li.append(body);
      const more = s.problems.slice(1).concat(s.notes);
      if (more.length) {
        const box = el('details');
        box.append(el('summary', `자세히 (${more.length})`));
        const ul = el('ul');
        for (const line of more.slice(0, 500)) ul.append(el('li', line));
        if (more.length > 500) ul.append(el('li', `… ${more.length - 500}개 더 (JSON으로 저장해서 보세요)`));
        box.append(ul);
        if (s.status === 'FAIL' || s.status === 'WARN') box.open = true;
        li.append(box);
      }
      return li;
    }

    function drawRecords() {
      const body = $('records').tBodies[0];
      body.replaceChildren();
      if (!report) return;
      const only = $('only-fail').checked;
      const rows = report.records.filter(r => !only || r.status !== 'PASS');
      for (const r of rows.slice(0, 2000)) {
        const tr = el('tr');
        const state = el('td', null, 'state');
        state.dataset.label = '결과';
        state.append(el('span', STATUS_KO[r.status], 'tag ' + r.status.toLowerCase()));
        const rec = el('td', r.record, 'rec');
        rec.dataset.label = '레코드';
        const ev = el('td', r.event || '');
        ev.dataset.label = '이벤트';
        const pr = el('td', r.problems.join(' / '), r.problems.length ? 'bad' : '');
        pr.dataset.label = '문제';
        tr.append(state, rec, ev, pr);
        body.append(tr);
      }
      if (!rows.length || rows.length > 2000) {
        const tr = el('tr');
        const td = el('td', rows.length ? `… ${rows.length - 2000}개 더 (JSON으로 저장해서 보세요)` : (only ? '실패한 레코드가 없어요.' : '레코드가 없어요.'), 'empty');
        td.colSpan = 4;
        tr.append(td);
        body.append(tr);
      }
    }
    $('only-fail').addEventListener('change', drawRecords);

    function draw() {
      const kind = report.verdict === 'VALID' ? 'ok' : report.verdict === 'INVALID' ? 'bad' : 'warn';
      const verdict = el('div', null, 'verdict ' + kind);
      verdict.append(el('strong', `판정: ${AuditVerify.VERDICT_KO[report.verdict]} (${report.verdict})`), el('span', SAYS[report.verdict]));
      if (report.first_fail) verdict.append(el('span', `처음 실패한 단계: ${report.first_fail}단계`));
      $('verdict').replaceChildren(verdict);
      const ids = $('ids');
      ids.replaceChildren();
      for (const [name, value] of [['bundle_id', report.bundle_id], ['키 목록 지문', report.keys_sha256]]) {
        if (!value) continue;
        const row = el('div', null, 'row');
        const copy = el('button', '복사', 'quiet');
        copy.type = 'button';
        copy.setAttribute('aria-label', name + ' 복사');
        copy.addEventListener('click', async () => {
          const done = await Site.copy(value);
          Site.toast(done ? name + '을(를) 복사했어요.' : '복사하지 못했어요. 직접 선택해서 복사하세요.', done ? 'ok' : 'bad');
        });
        row.append(el('span', name, 'sub'), el('code', value), copy);
        ids.append(row);
      }
      $('steps').replaceChildren(...report.steps.map(stepItem));
      drawRecords();
      $('result').hidden = false;
      $('result-title').focus();
    }

    $('save').addEventListener('click', () => {
      if (!report) return;
      const url = URL.createObjectURL(new Blob([JSON.stringify(report, null, 1)], {type: 'application/json'}));
      const a = el('a');
      a.href = url;
      a.download = (report.bundle_id ? report.bundle_id.slice(0, 16) : 'bundle') + '-verify.json';
      document.body.append(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 10000);
    });

    $('verify-form').addEventListener('submit', async e => {
      e.preventDefault();
      if (busy) return;
      const pin = $('pin').value.trim().toLowerCase();
      if (!file) { Site.toast('먼저 번들 파일을 고르세요.', 'bad'); $('bundle').focus(); return; }
      if (pin && !/^[0-9a-f]{64}$/.test(pin)) { Site.toast('지문은 64자리 16진수여야 해요.', 'bad'); $('pin').focus(); return; }
      if (file.size > MAX_BYTES) { Site.toast('512MB보다 큰 번들은 verify.py로 확인하세요.', 'bad'); return; }
      busy = true;
      const run = $('run');
      run.setAttribute('aria-busy', 'true');
      // The busy flag guards a second press; the button keeps its focus (a disabled one would drop it).
      $('state').textContent = '확인하는 중이에요…';
      const started = performance.now();
      try {
        const data = new Uint8Array(await file.arrayBuffer());
        report = await AuditVerify.verifyBundle(data, {keysSha256: pin ? [pin] : [], online: $('online').checked});
        $('state').textContent = `${((performance.now() - started) / 1000).toFixed(1)}초 걸렸어요.`;
        draw();
      } catch (problem) {
        $('state').textContent = '';
        Site.toast('확인하지 못했어요: ' + (problem && problem.message ? problem.message : String(problem)), 'bad');
      } finally {
        busy = false;
        run.removeAttribute('aria-busy');
      }
    });
  })();
}
