/* The browser verifier of NoteVocal dev releases (/dev/notevocal/verify.html, docs/devchannel.md).
   The same checks, in the same order, as the dev loader in the game, as tools/devchannel/verify_release.py and as the
   Java tests (tools/devchannel/test-vectors/devchannel.json): SSHSIG by a pinned YubiKey key, the audit-log inclusion proof
   (record -> Merkle path -> collector checkpoint -> rpi1 witness cosignature), the release rules, the module's SHA-256.
   Ed25519, Merkle and JSON primitives are the audit page's (/verify.js, AuditVerify), not a second copy.
   Nothing here is trusted from the server except the bytes it checks: the keys below are pinned in this file
   (config/devchannel/pins.json, tools/devchannel/embed-pins.py keeps them equal) and, with the online check, compared with
   the published audit registry and its DNS TXT pin. Release text is only ever set as text, never as HTML. */
'use strict';

const ReleaseVerify = (() => {
  const AV = typeof AuditVerify !== 'undefined' ? AuditVerify : globalThis.AuditVerify;
  const NAMESPACE = 'notevocal-dev', APPLICATION = 'ssh:notevocal-dev', CHANNEL = 'notevocal-dev', STREAM = 'devrelease';
  const SK_TYPE = 'sk-ssh-ed25519@openssh.com', ED_TYPE = 'ssh-ed25519';
  const MAX_VALID_MS = 30 * 86400000, RECORD_SKEW_MS = 600000, FUTURE_MS = 120000;
  const DOH = 'https://cloudflare-dns.com/dns-query?name=_audit-keys.noteblock.kr&type=TXT';
  const FILES_AUDIT = 'https://files.noteblock.kr/audit/';
  const enc = new TextEncoder();
  const RE_HEX64 = /^[0-9a-f]{64}$/, RE_COMMIT = /^[0-9a-f]{40}$/, RE_REPO = /^https:\/\/github\.com\/[A-Za-z0-9._-]+\/[A-Za-z0-9._-]+$/;
  const STEP_KO = {signature: '서명 (YubiKey)', proof: '감사 기록 포함 증명', manifest: '릴리스 규칙', module: '모듈 파일', build: '내가 빌드한 파일과 비교', source: '소스 저장소 교차 확인', loader: '내 로더 jar 확인', keys: '공개 키 교차 확인', natives: '네이티브 파일', nativefile: '내 네이티브 파일과 비교'};
  const KINDS = ['signature', 'proof', 'manifest', 'module', 'natives', 'keys', 'source'];
  const PLATFORMS = ['windows-x86_64', 'linux-x86_64', 'macos-aarch64', 'macos-x86_64'];
  const NATIVES_LOADER_MIN = '0.3.0';
  const RE_NATIVE_URL = /^[A-Za-z0-9][A-Za-z0-9._+-]{0,127}$/;

  // The keys this page pins. Do not edit by hand: tools/devchannel/embed-pins.py copies config/devchannel/pins.json here.
  const PINS = /*pins*/{
    "signers": [
      {
        "id": "primary",
        "type": "sk-ssh-ed25519@openssh.com",
        "key": "AAAAGnNrLXNzaC1lZDI1NTE5QG9wZW5zc2guY29tAAAAIAZ9faye5wOA/ul6+ior8eEZ9S2cwjswtl5u32wVmxoFAAAAEXNzaDpub3Rldm9jYWwtZGV2",
        "application": "ssh:notevocal-dev",
        "uv": true
      }
    ],
    "audit": {
      "stream": "devrelease",
      "streamKey": {
        "key_id": "devrelease:002fe5a08652f04f",
        "pub": "YD3+vyFVQW8yHPsCbQJWqoqG7T2KMGUOlqiarPdX400="
      },
      "collector": [
        {
          "key_id": "collector:fe221e03b5775738",
          "pub": "d0KrCw2hWYzw3qIwn1P8jaVh+xmkQFx6ycVjrlyJ9Oc="
        }
      ],
      "witness": [
        {
          "key_id": "witness-rpi1:fcb42c09069d4ffd",
          "pub": "gKp8bz87ZVIEAArxJZRBaZuWhN2OK+Cz69t/akzEJks="
        }
      ]
    }
  }/*end-pins*/;

  // The official dev loaders (version -> SHA-256 of the jar as testers install it). Do not edit by hand: tools/devchannel/embed-pins.py copies config/devchannel/loaders.json here.
  const LOADERS = /*loaders*/{
    "loaders": [
      {
        "version": "0.1.0",
        "sha256": "fbef890089f8337171bfb136d1a4d5452d19c986674c491c5149ae3fc850fe70",
        "built": "2026-12-20"
      },
      {
        "version": "0.2.0",
        "sha256": "2929f897b4564d963b19c1bd06e640473a45d33d6c5ae5cc16a0407089c99e31",
        "built": "2026-12-21"
      },
      {
        "version": "0.2.1",
        "sha256": "608b151d53f9d5b124ad24356cbce8cfc8fa04352d587c8405e8b9634cd4ccce",
        "built": "2026-12-21"
      },
      {
        "version": "0.2.2",
        "sha256": "3d9f07d03a322f854338e96de386c7798f6135aa2192b71c2a79fe60792e6206",
        "built": "2026-12-21"
      },
      {
        "version": "0.2.3",
        "sha256": "3364707c2fc65a82324f38fbe205d0f9f17cf7356bcbdf833e641a31990024d5",
        "built": "2026-12-21"
      },
      {
        "version": "0.2.4",
        "sha256": "7c0b9d5289f332c3c7f4aca15471e96a116aaf716c228e450ae4c196ddb341a6",
        "built": "2026-12-21"
      },
      {
        "version": "0.3.0",
        "sha256": "742252ae217cf9b4a15e9be53afaa66ac0e1702b94f7b71266498809be6f332e",
        "built": "2026-12-21"
      }
    ]
  }/*end-loaders*/;

  class Refused extends Error {}
  /** A check that could not be made (offline, rate limit): shown as a warning, never changes the verdict. */
  class Warned extends Error {}
  const hex = b => AV.hex(b);
  const sha256 = async b => new Uint8Array(await crypto.subtle.digest('SHA-256', b));
  const concat = (...p) => { let n = 0; for (const x of p) n += x.length; const o = new Uint8Array(n); let i = 0; for (const x of p) { o.set(x, i); i += x.length; } return o; };
  const sstr = b => concat(new Uint8Array([b.length >>> 24, (b.length >>> 16) & 255, (b.length >>> 8) & 255, b.length & 255]), b);
  const eq = (a, b) => a.length === b.length && a.every((x, i) => x === b[i]);
  const isInt = v => typeof v === 'number' && Number.isInteger(v);
  const text = b => new TextDecoder('utf-8', {fatal: true}).decode(b);
  function b64(s, what) {
    const b = AV.b64dec(s);
    if (b === null) throw new Refused(what + '이(가) base64가 아니에요');
    return b;
  }
  function parseJson(bytes) {
    try { return AV.parseJson(bytes); } catch (e) { throw new Refused('올바른 JSON이 아니에요'); }
  }
  function parseIso(s) {
    const m = typeof s === 'string' && /^(\d{4})-(\d\d)-(\d\d)T(\d\d):(\d\d):(\d\d)Z$/.exec(s);
    if (!m) throw new Refused('시각 형식이 올바르지 않아요');
    return Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6]);
  }
  const vkey = v => v.split(/[.+-]/).map(x => /^\d+$/.test(x) ? [0, +x] : [1, x]);
  function vless(a, b) {
    const x = vkey(a), y = vkey(b);
    for (let i = 0; i < Math.max(x.length, y.length); i++) {
      const p = x[i] || [0, 0], q = y[i] || [0, 0];
      if (p[0] !== q[0]) return p[0] < q[0];
      if (p[1] !== q[1]) return p[1] < q[1];
    }
    return false;
  }

  class Reader {
    constructor(b) { this.b = b; this.i = 0; }
    take(n) { if (n < 0 || this.i + n > this.b.length) throw new Refused('SSH 구조가 중간에 끊겼어요'); const o = this.b.subarray(this.i, this.i + n); this.i += n; return o; }
    u32() { const t = this.take(4); return ((t[0] << 24) | (t[1] << 16) | (t[2] << 8) | t[3]) >>> 0; }
    string() { return this.take(this.u32()); }
    done() { return this.i === this.b.length; }
  }
  const ascii = b => { let s = ''; for (const c of b) s += String.fromCharCode(c); return s; };

  // ---------------------------------------------------------------- signature
  async function checkSignature(sigText, manifest, pins) {
    const m = /^-----BEGIN SSH SIGNATURE-----\r?\n([A-Za-z0-9+/=\r\n]+?)\r?\n?-----END SSH SIGNATURE-----\r?\n?$/.exec(sigText);
    if (!m) throw new Refused('SSHSIG 형식(BEGIN SSH SIGNATURE)이 아니에요');
    const r = new Reader(b64(m[1].replace(/\s+/g, ''), 'signature'));
    if (ascii(r.take(6)) !== 'SSHSIG' || r.u32() !== 1) throw new Refused('SSHSIG 버전 1이 아니에요');
    const blob = r.string(), ns = r.string(); r.string();
    const hashalg = ascii(r.string()), sigblob = r.string();
    if (!r.done()) throw new Refused('SSHSIG 끝에 남는 바이트가 있어요');
    if (ascii(ns) !== NAMESPACE) throw new Refused('네임스페이스가 ' + NAMESPACE + '이(가) 아니에요');
    if (hashalg !== 'sha256' && hashalg !== 'sha512') throw new Refused('지원하지 않는 해시예요: ' + hashalg);
    const signer = pins.signers.find(s => eq(b64(s.key, 'pinned key'), blob));
    if (!signer) throw new Refused('서명한 키가 이 페이지에 고정된 키가 아니에요');
    const kr = new Reader(blob);
    const ktype = ascii(kr.string()), pub = kr.string();
    const app = ktype === SK_TYPE ? text(kr.string()) : null;
    if ((ktype !== SK_TYPE && ktype !== ED_TYPE) || pub.length !== 32 || !kr.done()) throw new Refused('공개키 형식이 올바르지 않아요');
    const sr = new Reader(sigblob);
    if (ascii(sr.string()) !== ktype) throw new Refused('서명 종류가 키 종류와 달라요');
    const sig = sr.string();
    const digest = new Uint8Array(await crypto.subtle.digest(hashalg === 'sha512' ? 'SHA-512' : 'SHA-256', manifest));
    const signed = concat(enc.encode('SSHSIG'), sstr(ns), sstr(new Uint8Array(0)), sstr(enc.encode(hashalg)), sstr(digest));
    let detail = `키 \`${signer.id}\` (${ktype})`, data;
    if (ktype === SK_TYPE) {
      const flags = sr.take(1)[0], counter = sr.take(4);
      if (!sr.done()) throw new Refused('서명 데이터 끝에 남는 바이트가 있어요');
      if (app !== APPLICATION) throw new Refused(`키 application이 ${JSON.stringify(app)}이에요 (기대값 ${JSON.stringify(APPLICATION)})`);
      if (!(flags & 1)) throw new Refused('서명에 터치(사용자 존재) 확인이 없어요');
      if (signer.uv && !(flags & 4)) throw new Refused('서명에 PIN(사용자 확인)이 없어요');
      data = concat(await sha256(enc.encode(app)), new Uint8Array([flags]), counter, await sha256(signed));
      detail += ` · 터치${flags & 4 ? ' + PIN' : ''} 확인 · 서명 횟수 ${((counter[0] << 24) | (counter[1] << 16) | (counter[2] << 8) | counter[3]) >>> 0}`;
    } else {
      if (!sr.done()) throw new Refused('서명 데이터 끝에 남는 바이트가 있어요');
      data = signed;
    }
    if (!(await AV.edVerify(pub, data, sig))) throw new Refused('서명이 manifest.json과 맞지 않아요');
    return detail;
  }

  // ---------------------------------------------------------------- audit proof
  async function edCtx(pubB64, ctx, body, sigB64, what) {
    const h = await sha256(enc.encode(body));
    if (!(await AV.edVerify(b64(pubB64, 'pinned key'), concat(ctx, new Uint8Array([0]), h), b64(sigB64, what + ' signature')))) throw new Refused(what + ' 서명이 올바르지 않아요');
    return h;
  }
  function pinned(list, keyId, what) {
    const k = list.find(x => x.key_id === keyId);
    if (!k) throw new Refused(`${what} 키 ${keyId}이(가) 고정된 키가 아니에요`);
    return k.pub;
  }
  async function checkProof(proofRaw, manifestRaw, manifest, pins, now) {
    let p, rec, ck, cs, inc, path;
    try {
      p = parseJson(proofRaw);
      if (p.schema !== 1) throw new Error('schema');
      rec = parseJson(enc.encode(p.record.body_jcs)); ck = parseJson(enc.encode(p.checkpoint.body_jcs)); cs = parseJson(enc.encode(p.cosig.body_jcs));
      inc = p.inclusion;
      if (!isInt(inc.index) || !isInt(inc.size) || !Array.isArray(inc.path) || !inc.path.every(x => typeof x === 'string' && RE_HEX64.test(x))) throw new Error('inclusion');
      path = inc.path.map(AV.fromHex);
      if (typeof p.record.sig !== 'string' || typeof p.checkpoint.sig !== 'string' || typeof p.cosig.sig !== 'string') throw new Error('sig');
    } catch (e) { throw new Refused('증명 파일 형식이 올바르지 않아요'); }
    const audit = pins.audit;
    const msha = hex(await sha256(manifestRaw));
    if (p.manifest_sha256 !== msha) throw new Refused('증명이 다른 manifest의 것이에요');
    const sk = audit.streamKey;
    if (rec.stream !== STREAM || rec.event !== 'release' || rec.key_id !== sk.key_id) throw new Refused('기록이 고정된 키의 devrelease 릴리스 기록이 아니에요');
    const d = rec.data || {};
    if (d.channel !== CHANNEL || d.manifest_seq !== manifest.seq || d.manifest_sha256 !== msha) throw new Refused('기록이 다른 manifest를 가리켜요');
    if (Math.abs(rec.ts - parseIso(manifest.issued)) > RECORD_SKEW_MS) throw new Refused('기록 시각이 manifest 발행 시각과 너무 멀어요');
    const rh = await edCtx(sk.pub, AV.CTX_RECORD, p.record.body_jcs, p.record.sig, 'record');
    const root = await AV.merkleRootFromPath(inc.index, inc.size, rh, path);
    if (root === null) throw new Refused('머클 경로가 맞지 않아요');
    const ch = await edCtx(pinned(audit.collector, ck.key_id, 'collector'), AV.CTX_CKPT, p.checkpoint.body_jcs, p.checkpoint.sig, 'checkpoint');
    const e = (ck.streams || []).find(x => x.stream === rec.stream && x.boot === rec.boot);
    if (!e || !(e.from <= rec.seq && rec.seq <= e.to) || e.to - e.from + 1 !== inc.size || rec.seq - e.from !== inc.index || e.root !== hex(root)) throw new Refused('체크포인트가 이 기록을 포함하지 않아요');
    if (ck.ts < rec.ts || ck.ts > now + FUTURE_MS) throw new Refused('체크포인트 시각이 이상해요');
    if (cs.obj !== 'cosig' || cs.ckpt !== ck.id || cs.ckpt_hash !== hex(ch)) throw new Refused('증인 서명이 다른 체크포인트의 것이에요');
    await edCtx(pinned(audit.witness, cs.key_id, 'witness'), AV.CTX_COSIG, p.cosig.body_jcs, p.cosig.sig, 'witness cosignature');
    if (cs.ts < ck.ts) throw new Refused('증인 서명이 체크포인트보다 앞서요');
    const when = new Date(ck.ts).toISOString().replace('T', ' ').slice(0, 19) + 'Z';
    return `체크포인트 #${ck.id} (${when})에 기록이 들어 있고, 증인 \`${cs.key_id}\`이(가) 서명했어요`;
  }

  // ---------------------------------------------------------------- release rules and module
  const canonicalUuid = u => { const x = u.trim().toLowerCase(); return /^[0-9a-f]{32}$/.test(x) ? `${x.slice(0, 8)}-${x.slice(8, 12)}-${x.slice(12, 16)}-${x.slice(16, 20)}-${x.slice(20)}` : x; };
  /** SHA-256 over UTF-8 of "notevocal-dev-tester/v1\n" + salt + "\n" + uuid (lowercase, dashes): the entry of allow_hashed. */
  const testerHash = async (salt, uuid) => hex(await sha256(enc.encode(`notevocal-dev-tester/v1\n${salt}\n${canonicalUuid(uuid)}`)));
  const testerCount = m => m.allow_hashed ? m.allow_hashed.sha256.length : m.allow.length;
  async function checkManifest(raw, now, o) {
    const m = parseJson(raw);
    if (m === null || typeof m !== 'object' || Array.isArray(m) || m.schema !== 1 || m.channel !== CHANNEL) throw new Refused('manifest의 schema나 channel이 달라요');
    const seq = m.seq;
    if (!isInt(seq) || seq < 1) throw new Refused('seq가 올바르지 않아요');
    const issued = parseIso(m.issued), expires = parseIso(m.expires);
    if (expires <= issued || expires - issued > MAX_VALID_MS) throw new Refused('유효기간이 30일보다 길어요');
    if (now >= expires) throw new Refused('만료됐어요 (' + m.expires + ')');
    if (issued > now + FUTURE_MS) throw new Refused('발행 시각이 미래예요');
    if (o.lastSeq !== null && o.lastSeq !== undefined && seq <= o.lastSeq) throw new Refused(`seq ${seq}이(가) 마지막으로 받은 ${o.lastSeq}보다 새롭지 않아요`);
    if (!Array.isArray(m.revoked) || !m.revoked.every(isInt)) throw new Refused('철회 목록이 올바르지 않아요');
    if (m.revoked.includes(seq)) throw new Refused(`seq ${seq}은(는) 철회됐어요`);
    if (o.mc && !(Array.isArray(m.mc) && m.mc.includes(o.mc))) throw new Refused(`이 릴리스는 Minecraft ${o.mc}을(를) 지원하지 않아요`);
    const lo = m.loader && m.loader.min;
    if (o.loader && lo && vless(o.loader, lo)) throw new Refused(`로더 ${o.loader}은(는) 필요한 ${lo}보다 낮아요`);
    if (('allow' in m) === ('allow_hashed' in m)) throw new Refused('manifest에는 allow와 allow_hashed 중 정확히 하나만 있어야 해요');
    let listed;
    if ('allow' in m) {
      if (!Array.isArray(m.allow)) throw new Refused('allow 목록이 올바르지 않아요');
      listed = u => m.allow.some(a => String(a).toLowerCase() === u.toLowerCase());
    } else {
      const h = m.allow_hashed;
      if (!(h && typeof h === 'object' && typeof h.salt === 'string' && /^[0-9a-f]{32}$/.test(h.salt) && Array.isArray(h.sha256) && h.sha256.every(x => typeof x === 'string' && RE_HEX64.test(x)))) throw new Refused('allow_hashed 형식이 올바르지 않아요');
      listed = async u => h.sha256.includes(await testerHash(h.salt, u));
    }
    if (o.uuid && !(await listed(o.uuid))) throw new Refused('이 계정은 테스터 목록에 없어요');
    const mod = m.module;
    if (!(mod && typeof mod === 'object' && typeof mod.version === 'string' && typeof mod.url === 'string' && typeof mod.sha256 === 'string' && RE_HEX64.test(mod.sha256) && isInt(mod.size) && mod.size > 0)) throw new Refused('모듈 항목이 올바르지 않아요');
    if (!/^[A-Za-z0-9._+-]+\.jar$/.test(mod.url)) throw new Refused('모듈 주소는 평범한 파일 이름이어야 해요');
    if ('natives' in m) checkNativesEntry(m.natives, lo);
    return m;
  }
  /** `natives`: exactly version, abi, files; the four known platforms only; each file exactly url, size, sha256; loader.min >= 0.3.0. */
  function checkNativesEntry(n, lo) {
    const exact = (o, keys) => o !== null && typeof o === 'object' && !Array.isArray(o) && Object.keys(o).length === keys.length && keys.every(k => k in o);
    if (!exact(n, ['version', 'abi', 'files'])) throw new Refused('natives에는 version, abi, files만 있어야 해요');
    if (!(typeof n.version === 'string' && RE_NATIVE_URL.test(n.version))) throw new Refused('natives 버전이 올바르지 않아요');
    if (!(isInt(n.abi) && n.abi >= 1)) throw new Refused('natives abi가 올바르지 않아요');
    const files = n.files;
    if (!(files !== null && typeof files === 'object' && !Array.isArray(files) && Object.keys(files).length)) throw new Refused('natives에 파일이 없어요');
    for (const [plat, f] of Object.entries(files)) {
      if (!PLATFORMS.includes(plat)) throw new Refused(`알 수 없는 natives 플랫폼이에요 (${plat})`);
      if (!exact(f, ['url', 'size', 'sha256'])) throw new Refused('natives 파일 항목에는 url, size, sha256만 있어야 해요');
      if (!(typeof f.url === 'string' && RE_NATIVE_URL.test(f.url))) throw new Refused('natives 주소는 평범한 파일 이름이어야 해요');
      if (!(isInt(f.size) && f.size > 0)) throw new Refused('natives 크기가 올바르지 않아요');
      if (!(typeof f.sha256 === 'string' && RE_HEX64.test(f.sha256))) throw new Refused('natives sha256이 올바르지 않아요');
    }
    if (!lo || vless(lo, NATIVES_LOADER_MIN)) throw new Refused(`natives가 있는 릴리스는 필요한 로더가 ${NATIVES_LOADER_MIN} 이상이어야 해요`);
  }
  /** files = {platform: bytes | null}: what was fetched (null = could not be). */
  async function checkNativeFiles(m, files) {
    const n = m.natives;
    if (n === undefined) return '이 릴리스에는 네이티브 파일이 없어요 (로더에 들어 있는 엔진을 써요)';
    const done = [];
    for (const plat of PLATFORMS) {
      if (!(plat in n.files) || !(plat in files)) continue;
      const f = n.files[plat], b = files[plat];
      if (b === null || b === undefined) throw new Refused(`${plat} 파일을 받지 못했어요 (${f.url})`);
      if (b.length !== f.size || hex(await sha256(b)) !== f.sha256) throw new Refused(`${plat} 파일이 manifest와 달라요 (크기나 sha256)`);
      done.push(plat);
    }
    if (!done.length) throw new Refused('확인한 네이티브 파일이 없어요');
    return `네이티브 ${n.version} (abi ${n.abi}): ${done.join(', ')}의 크기와 sha256이 같아요`;
  }
  async function matchNativeFile(m, data) {
    const n = m.natives;
    if (n === undefined) throw new Refused('이 릴리스에는 네이티브 파일이 없어요');
    const h = hex(await sha256(data));
    const hit = PLATFORMS.filter(p => p in n.files && n.files[p].sha256 === h && n.files[p].size === data.length);
    if (!hit.length) throw new Refused(`sha256 \`${h}\`이(가) 이 릴리스의 어떤 네이티브 파일과도 달라요`);
    return `릴리스의 ${hit.join(', ')}와(과) 같은 바이트예요 (${n.files[hit[0]].url})`;
  }
  /** Display copy of `natives` when it has the expected shape (the manifest step is what refuses a bad one). */
  function nativesInfo(m) {
    const n = m && m.natives;
    if (!(n && typeof n === 'object' && n.files && typeof n.files === 'object')) return null;
    return {version: n.version, abi: n.abi, files: Object.fromEntries(Object.entries(n.files).filter(([, f]) => f && typeof f === 'object').map(([p, f]) => [p, {url: f.url, size: f.size, sha256: f.sha256}]))};
  }
  /** module.source when well formed (informational, like the loader), else null. */
  function sourceOf(m) {
    const s = m && m.module && m.module.source;
    return s && typeof s.repo === 'string' && typeof s.commit === 'string' && RE_REPO.test(s.repo) && RE_COMMIT.test(s.commit) ? {repo: s.repo, commit: s.commit} : null;
  }
  async function checkModule(m, jar) {
    const h = hex(await sha256(jar));
    if (jar.length !== m.module.size || h !== m.module.sha256) throw new Refused(`받은 파일(${jar.length}바이트, sha256 \`${h.slice(0, 16)}…\`)이 manifest(${m.module.size}바이트, \`${m.module.sha256.slice(0, 16)}…\`)와 달라요`);
    return `${jar.length.toLocaleString('ko-KR')}바이트 · sha256 \`${h}\``;
  }

  // ---------------------------------------------------------------- the pinned audit keys against the published registry
  async function checkKeys(pins, registry, dnsPin) {
    if (!dnsPin) throw new Refused('비교할 DNS TXT 고정값이 없어요');
    const fp = hex(await sha256(AV.jcs(registry)));
    if (fp !== dnsPin) throw new Refused(`files.noteblock.kr의 키 목록(\`${fp.slice(0, 16)}…\`)이 DNS TXT가 고정한 것(\`${dnsPin.slice(0, 16)}…\`)과 달라요`);
    const byId = new Map(registry.keys.map(k => [k.key_id, k]));
    const wanted = [[pins.audit.streamKey, 'stream'], ...pins.audit.collector.map(k => [k, 'collector']), ...pins.audit.witness.map(k => [k, 'witness'])];
    for (const [k, role] of wanted) {
      const r = byId.get(k.key_id);
      if (!r || r.pub !== k.pub || r.role !== role) throw new Refused(`고정한 ${role} 키 ${k.key_id}이(가) 공개 키 목록에 없어요`);
      if (r.revoked) throw new Refused(`고정한 ${role} 키 ${k.key_id}이(가) 공개 키 목록에서 철회됐어요`);
    }
    return `키 목록 serial ${registry.serial} (\`${fp.slice(0, 16)}…\`)가 DNS TXT로 고정돼 있고, 고정한 키 ${wanted.length}개가 모두 일치해요`;
  }

  // ---------------------------------------------------------------- source repository and the tester's own loader
  /** The public repo's tag notevocal-module-<version> must name the manifest's module.source.commit. tag: {commit} | {missing} | {unreachable}. */
  function checkSource(m, tag) {
    const src = sourceOf(m);
    if (!src) throw new Warned('이 릴리스에는 소스 정보(module.source)가 없어요');
    if (!tag || tag.unreachable) throw new Warned('GitHub에서 태그를 읽지 못했어요 (' + ((tag && tag.unreachable) || '오프라인') + ')');
    const name = 'notevocal-module-' + m.module.version;
    if (tag.missing) throw new Refused(`저장소에 태그 ${name}이(가) 없어요`);
    if (tag.commit !== src.commit) throw new Refused(`태그 ${name}은(는) 커밋 ${tag.commit.slice(0, 12)}을(를) 가리키는데 manifest는 ${src.commit.slice(0, 12)}라고 해요`);
    return `태그 \`${name}\` = 커밋 \`${src.commit.slice(0, 12)}\` (${src.repo.replace('https://github.com/', '')})`;
  }
  /** A loader jar the tester installed: one of ours (SHA-256 of the file), and new enough for the release's loader.min? */
  async function checkLoader(jar, loaders, m) {
    const h = hex(await sha256(jar));
    const entry = loaders.loaders.find(l => l.sha256 === h);
    if (!entry) throw new Refused(`이 파일(sha256 \`${h.slice(0, 16)}…\`)은 공식 로더 목록에 없어요`);
    const lo = m && m.loader && m.loader.min;
    if (lo && vless(entry.version, lo)) throw new Refused(`공식 로더 ${entry.version}이지만 이 릴리스는 ${lo} 이상이 필요해요`);
    return `공식 로더 ${entry.version}이에요${lo ? ` (필요한 ${lo} 이상을 만족해요)` : ''}`;
  }

  // ---------------------------------------------------------------- the whole check
  /** Every step runs; `kind` is the first failed release step ('ok' when none), the same word the Python and Java verifiers give. */
  async function verify(manifestRaw, sigText, proofRaw, o = {}) {
    const pins = o.pins || PINS, now = o.now === undefined ? Date.now() : o.now;
    const steps = [];
    let info = {};
    const run = async (id, fn, skip) => {
      const step = {id, title: STEP_KO[id], status: 'PASS', detail: ''};
      steps.push(step);
      if (skip) { step.status = 'SKIP'; step.detail = skip; return; }
      try { step.detail = (await fn()) || ''; }
      catch (e) {
        step.status = e instanceof Warned ? 'WARN' : 'FAIL';
        step.detail = e instanceof Refused || e instanceof Warned ? e.message : `입력 형식이 올바르지 않아요 (${e && e.name}: ${e && e.message})`;
      }
    };
    await run('signature', () => checkSignature(sigText, manifestRaw, pins));
    let manifest = null;
    try { manifest = parseJson(manifestRaw); } catch (_) { manifest = null; }
    try {
      const mod = manifest.module;
      info = {seq: manifest.seq, issued: manifest.issued, expires: manifest.expires, version: mod.version, sha256: mod.sha256, size: mod.size,
        testers: testerCount(manifest), loaderMin: manifest.loader && manifest.loader.min, mc: manifest.mc, source: sourceOf(manifest), revoked: manifest.revoked, notes: manifest.notes, natives: nativesInfo(manifest)};
    } catch (_) { info = {}; }
    await run('proof', async () => {
      if (!manifest) throw new Refused('manifest를 읽을 수 없어요');
      return checkProof(proofRaw, manifestRaw, manifest, pins, now);
    });
    let checked = null;
    await run('manifest', async () => {
      checked = await checkManifest(manifestRaw, now, o);
      return `seq ${checked.seq} · ${checked.expires}까지 유효 · 테스터 ${testerCount(checked)}명`;
    });
    await run('module', () => checkModule(checked, o.jar), checked && o.jar ? null : (o.jar ? 'manifest가 거부돼서 건너뛰었어요' : '모듈 파일을 받지 못했어요'));
    await run('natives', () => checkNativeFiles(checked, o.nativesFiles || {}),
      checked && (o.nativesFiles || checked.natives === undefined) ? null : (checked ? '받지 않았어요' : 'manifest가 거부돼서 건너뛰었어요'));
    await run('keys', () => checkKeys(pins, o.registry, o.dnsPin), o.registry ? null : (o.onlineFailed ? '공개 키를 읽지 못했어요 (오프라인이거나 막혔어요). 이 페이지에 고정된 키로만 확인했어요' : '요청하지 않았어요'));
    const parsed = checked || manifest;
    await run('source', () => checkSource(parsed, o.sourceTag), o.sourceTag && parsed ? null : '요청하지 않았어요 (온라인 교차 확인을 켜면 확인해요)');
    await run('loader', () => checkLoader(o.loaderJar, o.loaders || LOADERS, parsed), o.loaderJar ? null : '로더 jar를 고르지 않았어요');
    let build = null;
    if (o.localJar && manifest) {
      const h = hex(await sha256(o.localJar));
      build = h === manifest.module.sha256 && o.localJar.length === manifest.module.size;
      steps.push({id: 'build', title: STEP_KO.build, status: build ? 'PASS' : 'FAIL',
        detail: build ? '릴리스와 같은 바이트예요' : `내 파일 sha256 \`${h}\`이(가) 릴리스의 \`${manifest.module.sha256}\`과(와) 달라요`});
    }
    if (o.localNative) await run('nativefile', () => matchNativeFile(parsed, o.localNative), parsed ? null : 'manifest를 읽을 수 없어요');
    const bad = steps.find(s => s.status === 'FAIL' && KINDS.includes(s.id));
    const kind = bad ? bad.id : 'ok';
    return {verdict: kind === 'ok' ? 'VALID' : 'INVALID', kind, steps, info, buildMatches: build};
  }

  async function fetchBytes(url, doh) {
    const r = await fetch(url, {cache: 'no-store', credentials: 'omit', referrerPolicy: 'no-referrer', headers: doh ? {Accept: 'application/dns-json'} : {}});
    if (!r.ok) throw new Error('HTTP ' + r.status);
    return new Uint8Array(await r.arrayBuffer());
  }
  async function onlineKeys() {
    const dnsPin = AV.txtPin(JSON.parse(text(await fetchBytes(DOH, true))));
    const registry = parseJson(await fetchBytes(FILES_AUDIT + 'keys.json'));
    return {registry, dnsPin};
  }

  /** GitHub API: the commit the tag notevocal-module-<version> names. {commit} | {missing} | {unreachable}. */
  async function onlineSource(source, version) {
    const m = /^https:\/\/github\.com\/([A-Za-z0-9._-]+)\/([A-Za-z0-9._-]+)$/.exec(source.repo);
    const base = `https://api.github.com/repos/${m[1]}/${m[2]}/git/`;
    const get = async path => {
      const r = await fetch(base + path, {cache: 'no-store', credentials: 'omit', referrerPolicy: 'no-referrer', headers: {Accept: 'application/vnd.github+json'}});
      if (r.status === 404) return null;
      if (!r.ok) throw new Error('HTTP ' + r.status);
      return r.json();
    };
    try {
      const ref = await get('ref/tags/notevocal-module-' + version);
      if (!ref) return {missing: true};
      let obj = ref.object;
      if (obj.type === 'tag') obj = (await get('tags/' + obj.sha)).object;
      return {commit: obj.sha};
    } catch (e) { return {unreachable: String(e && e.message || e).slice(0, 80)}; }
  }

  return {verify, PLATFORMS, checkNativesEntry, checkNativeFiles, matchNativeFile, onlineSource, checkSource, checkLoader, LOADERS, testerHash, checkSignature, checkProof, checkManifest, checkModule, checkKeys, sourceOf, fetchBytes, onlineKeys, Refused, PINS};
})();

if (typeof module !== 'undefined' && module.exports) module.exports = ReleaseVerify;

// ------------------------------------------------------------------ the page (/dev/notevocal/verify.html)
if (typeof document !== 'undefined' && document.getElementById('release-form')) {
  (() => {
    const $ = id => document.getElementById(id);
    const {el} = Site;
    const STATUS_KO = {PASS: '통과', FAIL: '실패', WARN: '경고', SKIP: '건너뜀'};
    const SAYS = {
      VALID: '릴리스 자체는 모든 확인을 통과했어요. 소유자의 YubiKey로 서명됐고, 공개 감사 기록에 남았고, 모듈 파일이 서명된 값과 같아요. (아래에 내 파일 확인이 있으면 그 결과도 같이 보세요.)',
      INVALID: '실패한 단계가 있어요. 아래에서 첫 실패를 보세요. 이 릴리스를 믿으면 안 돼요.',
    };
    let busy = false, again = false, localJar = null, loaderJar = null, localNative = null;
    /** The platforms this visitor's PC could run (macOS: both, the browser cannot tell the chip); everything when unknown. */
    function myPlatforms() {
      const ua = (navigator.userAgentData && navigator.userAgentData.platform || navigator.platform || '') + ' ' + (navigator.userAgent || '');
      if (/win/i.test(ua) && !/darwin/i.test(ua)) return ['windows-x86_64'];
      if (/mac/i.test(ua)) return ['macos-aarch64', 'macos-x86_64'];
      if (/linux|x11/i.test(ua) && !/android/i.test(ua)) return ['linux-x86_64'];
      return ReleaseVerify.PLATFORMS;
    }

    /** Text with `code` spans (ids and hashes) as nodes: the release text is never parsed as HTML. */
    function rich(tag, text, cls) {
      const p = el(tag, null, cls);
      text.split('`').forEach((part, i) => { if (!part) return; p.append(i % 2 ? el('code', part) : document.createTextNode(part)); });
      return p;
    }
    function addRow(list, label, value, href) {
      const li = el('li');
      li.append(el('span', label + ' ', 'sub'));
      if (href) { const a = el('a', value); a.href = href; a.rel = 'noopener noreferrer'; li.append(a); } else li.append(el('span', value, 'mono'));
      list.append(li);
    }
    function draw(rep) {
      $('result').hidden = false;
      const v = $('verdict');
      v.replaceChildren();
      const own = rep.steps.some(s => s.status === 'FAIL' && (s.id === 'loader' || s.id === 'build' || s.id === 'nativefile'));
      v.className = 'verdict ' + (rep.verdict === 'VALID' && !own ? 'ok' : 'bad');
      v.append(el('strong', rep.verdict === 'VALID' ? '유효 (VALID)' : '무효 (INVALID)'), el('span', SAYS[rep.verdict]));
      if (rep.verdict === 'VALID' && own) v.append(el('span', '내가 고른 파일 중 실패한 것이 있어요. 아래 단계를 보세요.'));
      const steps = $('steps');
      steps.replaceChildren();
      for (const s of rep.steps) {
        const li = el('li');
        li.append(el('span', STATUS_KO[s.status] || s.status, 'tag ' + s.status.toLowerCase()));
        const body = el('div');
        body.append(el('p', s.title), rich('p', s.detail, s.status === 'FAIL' ? 'bad' : 'sub'));
        li.append(body);
        steps.append(li);
      }
      const i = rep.info, list = $('info');
      list.replaceChildren();
      if (i && i.seq !== undefined) {
        addRow(list, '순번', String(i.seq));
        addRow(list, '모듈 버전', i.version);
        addRow(list, '모듈 SHA-256', i.sha256);
        addRow(list, '발행', i.issued + '  (만료 ' + i.expires + ')');
        addRow(list, '테스터 수', i.testers + '명');
        addRow(list, '필요한 로더', (i.loaderMin || '-') + ' 이상');
        addRow(list, '지원하는 Minecraft', (i.mc || []).join(', '));
        if (i.revoked && i.revoked.length) addRow(list, '철회된 순번', i.revoked.join(', '));
        else addRow(list, '철회된 순번', '없어요');
        if (i.notes && i.notes.length) for (const n of i.notes) addRow(list, '릴리스 노트', String(n));
        else addRow(list, '릴리스 노트', '없어요');
        if (i.natives) {
          addRow(list, '네이티브 엔진', `${i.natives.version} · abi ${i.natives.abi}`);
          for (const [plat, f] of Object.entries(i.natives.files)) addRow(list, '  ' + plat, `${f.size.toLocaleString('ko-KR')}바이트 · ${f.sha256} · ${f.url}`);
        } else addRow(list, '네이티브 엔진', '이 릴리스에는 없어요 (로더에 들어 있는 엔진을 써요)');
        if (i.source) {
          addRow(list, '소스 저장소', i.source.repo, i.source.repo);
          addRow(list, '소스 커밋', i.source.commit, `${i.source.repo}/commit/${i.source.commit}`);
        } else addRow(list, '소스 저장소', '이 릴리스에는 소스 정보가 없어요');
      }
    }
    async function run() {
      if (busy) { again = true; return; }  // a file was picked while a check runs: check again when it ends
      busy = true;
      const btn = $('run');
      btn.setAttribute('aria-busy', 'true');
      $('state').textContent = '확인하는 중이에요…';
      try {
        const base = './';
        let raw, sig, proof, manifest, jar = null;
        try {
          [raw, sig, proof] = await Promise.all(['manifest.json', 'manifest.json.sig', 'manifest.proof.json'].map(n => ReleaseVerify.fetchBytes(base + n)));
          manifest = JSON.parse(new TextDecoder().decode(raw));
        } catch (e) { throw new Error('릴리스 파일을 받지 못했어요 (' + e.message + ')'); }
        try { jar = await ReleaseVerify.fetchBytes(base + manifest.module.url); } catch (_) { jar = null; }
        const o = {jar, localJar, loaderJar, localNative, uuid: $('uuid').value.trim() || null};
        if (manifest.natives && manifest.natives.files && typeof manifest.natives.files === 'object') {
          // my platform only by default (a few MB); the box fetches all four. A listed file that cannot be fetched is a failure, not a skip.
          const want = $('natives-all').checked ? ReleaseVerify.PLATFORMS : myPlatforms();
          o.nativesFiles = {};
          await Promise.all(Object.entries(manifest.natives.files).filter(([p]) => want.includes(p)).map(async ([p, f]) => {
            try { o.nativesFiles[p] = await ReleaseVerify.fetchBytes(base + f.url); } catch (_) { o.nativesFiles[p] = null; }
          }));
        }
        if ($('online').checked) {
          try { Object.assign(o, await ReleaseVerify.onlineKeys()); }
          catch (e) { o.onlineFailed = true; Site.toast('공개 키를 가져오지 못해서 키 교차 확인은 건너뛰었어요.', 'bad'); }
          const src = ReleaseVerify.sourceOf(manifest);
          o.sourceTag = src ? await ReleaseVerify.onlineSource(src, manifest.module.version) : {unreachable: '소스 정보 없음'};
        }
        const rep = await ReleaseVerify.verify(raw, new TextDecoder().decode(sig), proof, o);
        draw(rep);
        $('state').textContent = '';
        $('result-title').focus();
      } catch (problem) {
        $('state').textContent = '';
        Site.toast('확인하지 못했어요: ' + (problem && problem.message ? problem.message : String(problem)), 'bad');
      } finally {
        busy = false;
        btn.removeAttribute('aria-busy');
        if (again) { again = false; run(); }
      }
    }
    $('release-form').addEventListener('submit', e => { e.preventDefault(); run(); });
    const pickFile = (input, label, setter) => input.addEventListener('change', async () => {
      const f = input.files[0];
      setter(f ? new Uint8Array(await f.arrayBuffer()) : null);
      $(label).textContent = f ? `${f.name} (${f.size.toLocaleString('ko-KR')}바이트)` : '고른 파일이 없어요.';
      if (f) run();
    });
    pickFile($('local'), 'picked', v => { localJar = v; });
    pickFile($('loader'), 'picked-loader', v => { loaderJar = v; });
    pickFile($('native'), 'picked-native', v => { localNative = v; });
    $('natives-all').addEventListener('change', run);
    run();
  })();
}
