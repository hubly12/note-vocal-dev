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
  const STEP_KO = {signature: '서명 (YubiKey)', proof: '감사 기록 포함 증명', manifest: '릴리스 규칙', module: '모듈 파일', build: '내가 빌드한 파일과 비교', keys: '공개 키 교차 확인'};
  const KINDS = ['signature', 'proof', 'manifest', 'module', 'keys'];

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

  class Refused extends Error {}
  const hex = b => AV.hex(b);
  const sha256 = async b => new Uint8Array(await crypto.subtle.digest('SHA-256', b));
  const concat = (...p) => { let n = 0; for (const x of p) n += x.length; const o = new Uint8Array(n); let i = 0; for (const x of p) { o.set(x, i); i += x.length; } return o; };
  const sstr = b => concat(new Uint8Array([b.length >>> 24, (b.length >>> 16) & 255, (b.length >>> 8) & 255, b.length & 255]), b);
  const eq = (a, b) => a.length === b.length && a.every((x, i) => x === b[i]);
  const isInt = v => typeof v === 'number' && Number.isInteger(v);
  const text = b => new TextDecoder('utf-8', {fatal: true}).decode(b);
  function b64(s, what) {
    const b = AV.b64dec(s);
    if (b === null) throw new Refused(what + ' is not base64');
    return b;
  }
  function parseJson(bytes) {
    try { return AV.parseJson(bytes); } catch (e) { throw new Refused('not valid JSON'); }
  }
  function parseIso(s) {
    const m = typeof s === 'string' && /^(\d{4})-(\d\d)-(\d\d)T(\d\d):(\d\d):(\d\d)Z$/.exec(s);
    if (!m) throw new Refused('bad timestamp');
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
    take(n) { if (n < 0 || this.i + n > this.b.length) throw new Refused('truncated SSH structure'); const o = this.b.subarray(this.i, this.i + n); this.i += n; return o; }
    u32() { const t = this.take(4); return ((t[0] << 24) | (t[1] << 16) | (t[2] << 8) | t[3]) >>> 0; }
    string() { return this.take(this.u32()); }
    done() { return this.i === this.b.length; }
  }
  const ascii = b => { let s = ''; for (const c of b) s += String.fromCharCode(c); return s; };

  // ---------------------------------------------------------------- signature
  async function checkSignature(sigText, manifest, pins) {
    const m = /^-----BEGIN SSH SIGNATURE-----\r?\n([A-Za-z0-9+/=\r\n]+?)\r?\n?-----END SSH SIGNATURE-----\r?\n?$/.exec(sigText);
    if (!m) throw new Refused('not an armored SSHSIG');
    const r = new Reader(b64(m[1].replace(/\s+/g, ''), 'signature'));
    if (ascii(r.take(6)) !== 'SSHSIG' || r.u32() !== 1) throw new Refused('not an SSHSIG v1');
    const blob = r.string(), ns = r.string(); r.string();
    const hashalg = ascii(r.string()), sigblob = r.string();
    if (!r.done()) throw new Refused('trailing bytes in the SSHSIG');
    if (ascii(ns) !== NAMESPACE) throw new Refused('wrong namespace (not ' + NAMESPACE + ')');
    if (hashalg !== 'sha256' && hashalg !== 'sha512') throw new Refused('unsupported hash ' + hashalg);
    const signer = pins.signers.find(s => eq(b64(s.key, 'pinned key'), blob));
    if (!signer) throw new Refused('the signing key is not one of the pinned keys');
    const kr = new Reader(blob);
    const ktype = ascii(kr.string()), pub = kr.string();
    const app = ktype === SK_TYPE ? text(kr.string()) : null;
    if ((ktype !== SK_TYPE && ktype !== ED_TYPE) || pub.length !== 32 || !kr.done()) throw new Refused('unsupported or malformed public key');
    const sr = new Reader(sigblob);
    if (ascii(sr.string()) !== ktype) throw new Refused('signature type differs from the key type');
    const sig = sr.string();
    const digest = new Uint8Array(await crypto.subtle.digest(hashalg === 'sha512' ? 'SHA-512' : 'SHA-256', manifest));
    const signed = concat(enc.encode('SSHSIG'), sstr(ns), sstr(new Uint8Array(0)), sstr(enc.encode(hashalg)), sstr(digest));
    let detail = `key ${signer.id} (${ktype})`, data;
    if (ktype === SK_TYPE) {
      const flags = sr.take(1)[0], counter = sr.take(4);
      if (!sr.done()) throw new Refused('trailing bytes in the signature blob');
      if (app !== APPLICATION) throw new Refused(`key application is ${JSON.stringify(app)}, expected ${JSON.stringify(APPLICATION)}`);
      if (!(flags & 1)) throw new Refused('no user presence (touch) flag');
      if (signer.uv && !(flags & 4)) throw new Refused('no user verification (PIN) flag');
      data = concat(await sha256(enc.encode(app)), new Uint8Array([flags]), counter, await sha256(signed));
      detail += `, touch${flags & 4 ? ' + PIN' : ''}, counter ${((counter[0] << 24) | (counter[1] << 16) | (counter[2] << 8) | counter[3]) >>> 0}`;
    } else {
      if (!sr.done()) throw new Refused('trailing bytes in the signature blob');
      data = signed;
    }
    if (!(await AV.edVerify(pub, data, sig))) throw new Refused('the signature does not match the manifest bytes');
    return detail;
  }

  // ---------------------------------------------------------------- audit proof
  async function edCtx(pubB64, ctx, body, sigB64, what) {
    const h = await sha256(enc.encode(body));
    if (!(await AV.edVerify(b64(pubB64, 'pinned key'), concat(ctx, new Uint8Array([0]), h), b64(sigB64, what + ' signature')))) throw new Refused('bad ' + what + ' signature');
    return h;
  }
  function pinned(list, keyId, what) {
    const k = list.find(x => x.key_id === keyId);
    if (!k) throw new Refused(`${what} key ${keyId} is not pinned`);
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
    } catch (e) { throw new Refused('malformed proof'); }
    const audit = pins.audit;
    const msha = hex(await sha256(manifestRaw));
    if (p.manifest_sha256 !== msha) throw new Refused('the proof is for another manifest');
    const sk = audit.streamKey;
    if (rec.stream !== STREAM || rec.event !== 'release' || rec.key_id !== sk.key_id) throw new Refused('the record is not a devrelease release record of the pinned key');
    const d = rec.data || {};
    if (d.channel !== CHANNEL || d.manifest_seq !== manifest.seq || d.manifest_sha256 !== msha) throw new Refused('the record names another manifest');
    if (Math.abs(rec.ts - parseIso(manifest.issued)) > RECORD_SKEW_MS) throw new Refused("the record's time is far from the manifest's issue time");
    const rh = await edCtx(sk.pub, AV.CTX_RECORD, p.record.body_jcs, p.record.sig, 'record');
    const root = await AV.merkleRootFromPath(inc.index, inc.size, rh, path);
    if (root === null) throw new Refused('the Merkle path does not fit');
    const ch = await edCtx(pinned(audit.collector, ck.key_id, 'collector'), AV.CTX_CKPT, p.checkpoint.body_jcs, p.checkpoint.sig, 'checkpoint');
    const e = (ck.streams || []).find(x => x.stream === rec.stream && x.boot === rec.boot);
    if (!e || !(e.from <= rec.seq && rec.seq <= e.to) || e.to - e.from + 1 !== inc.size || rec.seq - e.from !== inc.index || e.root !== hex(root)) throw new Refused('the checkpoint does not contain the record');
    if (ck.ts < rec.ts || ck.ts > now + FUTURE_MS) throw new Refused("the checkpoint's time is implausible");
    if (cs.obj !== 'cosig' || cs.ckpt !== ck.id || cs.ckpt_hash !== hex(ch)) throw new Refused('the witness cosignature is for another checkpoint');
    await edCtx(pinned(audit.witness, cs.key_id, 'witness'), AV.CTX_COSIG, p.cosig.body_jcs, p.cosig.sig, 'witness cosignature');
    if (cs.ts < ck.ts) throw new Refused('the cosignature predates the checkpoint');
    const when = new Date(ck.ts).toISOString().replace('T', ' ').slice(0, 19) + 'Z';
    return `record in checkpoint #${ck.id} (${when}), cosigned by ${cs.key_id}`;
  }

  // ---------------------------------------------------------------- release rules and module
  const canonicalUuid = u => { const x = u.trim().toLowerCase(); return /^[0-9a-f]{32}$/.test(x) ? `${x.slice(0, 8)}-${x.slice(8, 12)}-${x.slice(12, 16)}-${x.slice(16, 20)}-${x.slice(20)}` : x; };
  /** SHA-256 over UTF-8 of "notevocal-dev-tester/v1\n" + salt + "\n" + uuid (lowercase, dashes): the entry of allow_hashed. */
  const testerHash = async (salt, uuid) => hex(await sha256(enc.encode(`notevocal-dev-tester/v1\n${salt}\n${canonicalUuid(uuid)}`)));
  const testerCount = m => m.allow_hashed ? m.allow_hashed.sha256.length : m.allow.length;
  async function checkManifest(raw, now, o) {
    const m = parseJson(raw);
    if (m === null || typeof m !== 'object' || Array.isArray(m) || m.schema !== 1 || m.channel !== CHANNEL) throw new Refused('wrong manifest schema or channel');
    const seq = m.seq;
    if (!isInt(seq) || seq < 1) throw new Refused('bad seq');
    const issued = parseIso(m.issued), expires = parseIso(m.expires);
    if (expires <= issued || expires - issued > MAX_VALID_MS) throw new Refused('validity window is longer than 30 days');
    if (now >= expires) throw new Refused('expired on ' + m.expires);
    if (issued > now + FUTURE_MS) throw new Refused('issued in the future');
    if (o.lastSeq !== null && o.lastSeq !== undefined && seq <= o.lastSeq) throw new Refused(`seq ${seq} is not newer than the last accepted ${o.lastSeq}`);
    if (!Array.isArray(m.revoked) || !m.revoked.every(isInt)) throw new Refused('bad revoked list');
    if (m.revoked.includes(seq)) throw new Refused(`seq ${seq} is revoked`);
    if (o.mc && !(Array.isArray(m.mc) && m.mc.includes(o.mc))) throw new Refused(`Minecraft ${o.mc} is not supported by this release`);
    const lo = m.loader && m.loader.min;
    if (o.loader && lo && vless(o.loader, lo)) throw new Refused(`loader ${o.loader} is older than ${lo}`);
    if (('allow' in m) === ('allow_hashed' in m)) throw new Refused('a manifest has exactly one of allow and allow_hashed');
    let listed;
    if ('allow' in m) {
      if (!Array.isArray(m.allow)) throw new Refused('bad allow list');
      listed = u => m.allow.some(a => String(a).toLowerCase() === u.toLowerCase());
    } else {
      const h = m.allow_hashed;
      if (!(h && typeof h === 'object' && typeof h.salt === 'string' && /^[0-9a-f]{32}$/.test(h.salt) && Array.isArray(h.sha256) && h.sha256.every(x => typeof x === 'string' && RE_HEX64.test(x)))) throw new Refused('bad allow_hashed');
      listed = async u => h.sha256.includes(await testerHash(h.salt, u));
    }
    if (o.uuid && !(await listed(o.uuid))) throw new Refused('this account is not on the tester list');
    const mod = m.module;
    if (!(mod && typeof mod === 'object' && typeof mod.version === 'string' && typeof mod.url === 'string' && typeof mod.sha256 === 'string' && RE_HEX64.test(mod.sha256) && isInt(mod.size) && mod.size > 0)) throw new Refused('bad module entry');
    if (!/^[A-Za-z0-9._+-]+\.jar$/.test(mod.url)) throw new Refused('module url must be a plain file name');
    return m;
  }
  /** module.source when well formed (informational, like the loader), else null. */
  function sourceOf(m) {
    const s = m && m.module && m.module.source;
    return s && typeof s.repo === 'string' && typeof s.commit === 'string' && RE_REPO.test(s.repo) && RE_COMMIT.test(s.commit) ? {repo: s.repo, commit: s.commit} : null;
  }
  async function checkModule(m, jar) {
    const h = hex(await sha256(jar));
    if (jar.length !== m.module.size || h !== m.module.sha256) throw new Refused(`size ${jar.length} / sha256 ${h.slice(0, 16)} differ from the manifest (${m.module.size} / ${m.module.sha256.slice(0, 16)})`);
    return `${jar.length} bytes, sha256 ${h}`;
  }

  // ---------------------------------------------------------------- the pinned audit keys against the published registry
  async function checkKeys(pins, registry, dnsPin) {
    if (!dnsPin) throw new Refused('no DNS TXT pin to compare with');
    const fp = hex(await sha256(AV.jcs(registry)));
    if (fp !== dnsPin) throw new Refused(`files.noteblock.kr's registry (${fp.slice(0, 16)}) is not the one the DNS TXT record pins (${dnsPin.slice(0, 16)})`);
    const byId = new Map(registry.keys.map(k => [k.key_id, k]));
    const wanted = [[pins.audit.streamKey, 'stream'], ...pins.audit.collector.map(k => [k, 'collector']), ...pins.audit.witness.map(k => [k, 'witness'])];
    for (const [k, role] of wanted) {
      const r = byId.get(k.key_id);
      if (!r || r.pub !== k.pub || r.role !== role) throw new Refused(`pinned ${role} key ${k.key_id} is not in the published registry`);
      if (r.revoked) throw new Refused(`pinned ${role} key ${k.key_id} is revoked in the published registry`);
    }
    return `registry serial ${registry.serial} (${fp.slice(0, 16)}) pinned by DNS TXT; ${wanted.length} pinned keys match`;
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
        step.status = 'FAIL';
        step.detail = e instanceof Refused ? e.message : `malformed input (${e && e.name}: ${e && e.message})`;
      }
    };
    await run('signature', () => checkSignature(sigText, manifestRaw, pins));
    let manifest = null;
    try { manifest = parseJson(manifestRaw); } catch (_) { manifest = null; }
    try {
      const mod = manifest.module;
      info = {seq: manifest.seq, issued: manifest.issued, expires: manifest.expires, version: mod.version, sha256: mod.sha256, size: mod.size,
        testers: testerCount(manifest), loaderMin: manifest.loader && manifest.loader.min, mc: manifest.mc, source: sourceOf(manifest), revoked: manifest.revoked, notes: manifest.notes};
    } catch (_) { info = {}; }
    await run('proof', async () => {
      if (!manifest) throw new Refused('manifest unreadable');
      return checkProof(proofRaw, manifestRaw, manifest, pins, now);
    });
    let checked = null;
    await run('manifest', async () => {
      checked = await checkManifest(manifestRaw, now, o);
      return `seq ${checked.seq}, valid until ${checked.expires}, ${testerCount(checked)} testers`;
    });
    await run('module', () => checkModule(checked, o.jar), checked && o.jar ? null : (o.jar ? 'manifest refused' : 'no jar given'));
    await run('keys', () => checkKeys(pins, o.registry, o.dnsPin), o.registry ? null : (o.onlineFailed ? 'could not read the public keys (offline or blocked); checked against the keys pinned in this page only' : 'not requested'));
    let build = null;
    if (o.localJar && manifest) {
      const h = hex(await sha256(o.localJar));
      build = h === manifest.module.sha256 && o.localJar.length === manifest.module.size;
      steps.push({id: 'build', title: STEP_KO.build, status: build ? 'PASS' : 'FAIL',
        detail: build ? 'same bytes as the release' : `sha256 ${h} differs from the release's ${manifest.module.sha256}`});
    }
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

  return {verify, testerHash, checkSignature, checkProof, checkManifest, checkModule, checkKeys, sourceOf, fetchBytes, onlineKeys, Refused, PINS};
})();

if (typeof module !== 'undefined' && module.exports) module.exports = ReleaseVerify;

// ------------------------------------------------------------------ the page (/dev/notevocal/verify.html)
if (typeof document !== 'undefined' && document.getElementById('release-form')) {
  (() => {
    const $ = id => document.getElementById(id);
    const {el} = Site;
    const STATUS_KO = {PASS: '통과', FAIL: '실패', WARN: '경고', SKIP: '건너뜀'};
    const SAYS = {
      VALID: '모든 단계를 통과했어요. 이 릴리스는 소유자의 YubiKey로 서명됐고, 공개 감사 기록에 남았고, 모듈 파일이 서명된 값과 같아요.',
      INVALID: '실패한 단계가 있어요. 아래에서 첫 실패를 보세요. 이 릴리스를 믿으면 안 돼요.',
    };
    let busy = false, localJar = null;

    function addRow(list, label, value, href) {
      const li = el('li');
      li.append(el('span', label + ' ', 'sub'));
      if (href) { const a = el('a', value); a.href = href; a.rel = 'noopener noreferrer'; li.append(a); } else li.append(el('span', value, 'mono'));
      list.append(li);
    }
    function draw(rep, now) {
      $('result').hidden = false;
      const v = $('verdict');
      v.replaceChildren();
      v.className = 'verdict ' + (rep.verdict === 'VALID' && rep.buildMatches !== false ? 'ok' : 'bad');
      v.append(el('strong', rep.verdict === 'VALID' ? '유효 (VALID)' : '무효 (INVALID)'), el('span', SAYS[rep.verdict]));
      const steps = $('steps');
      steps.replaceChildren();
      for (const s of rep.steps) {
        const li = el('li');
        li.append(el('span', STATUS_KO[s.status] || s.status, 'tag ' + s.status.toLowerCase()));
        const body = el('div');
        body.append(el('p', s.title), el('p', s.detail, s.status === 'FAIL' ? 'bad mono' : 'sub mono'));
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
        addRow(list, '로더 최소 버전 / Minecraft', `${i.loaderMin || '-'} / ${(i.mc || []).join(', ')}`);
        if (i.revoked && i.revoked.length) addRow(list, '철회된 순번', i.revoked.join(', '));
        if (i.source) {
          addRow(list, '소스 저장소', i.source.repo, i.source.repo);
          addRow(list, '소스 커밋', i.source.commit, `${i.source.repo}/commit/${i.source.commit}`);
        } else addRow(list, '소스 저장소', '이 릴리스에는 소스 정보가 없어요');
      }
    }
    async function run() {
      if (busy) return;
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
        const o = {jar, localJar, uuid: $('uuid').value.trim() || null};
        if ($('online').checked) {
          try { Object.assign(o, await ReleaseVerify.onlineKeys()); }
          catch (e) { o.onlineFailed = true; Site.toast('공개 키를 가져오지 못해서 교차 확인은 건너뛰었어요.', 'bad'); }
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
      }
    }
    $('release-form').addEventListener('submit', e => { e.preventDefault(); run(); });
    $('local').addEventListener('change', async () => {
      const f = $('local').files[0];
      localJar = f ? new Uint8Array(await f.arrayBuffer()) : null;
      $('picked').textContent = f ? `${f.name} (${f.size.toLocaleString('ko-KR')}바이트)` : '고른 파일이 없어요.';
      if (f) run();
    });
    run();
  })();
}
