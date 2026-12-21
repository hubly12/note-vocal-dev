// node tools/devchannel/test-verify-release.cjs <cases.json>
// Runs test vectors through the browser verifier (verify-release.js) and prints one JSON object
// {caseName: {kind, steps: {id: status}}}; test_devchannel.py compares it with the Python verifiers' verdicts.
'use strict';
const fs = require('fs');
const path = require('path');
// mc-vps keeps the browser verifier under sites/note-archive/web, the public repo under web/
const here = path.resolve(__dirname, '..', '..');
const web = [path.join(here, 'sites', 'note-archive', 'web'), path.join(here, 'web')].find(d => fs.existsSync(path.join(d, 'verify.js')));
const rv = [path.join(web, 'dev', 'notevocal', 'verify-release.js'), path.join(web, 'verify-release.js')].find(f => fs.existsSync(f));
globalThis.AuditVerify = require(path.join(web, 'verify.js'));
const RV = require(rv);
const vectors = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
(async () => {
  const out = {};
  const mode = process.argv[3];
  if (mode === 'js') AuditVerify.useEd25519('js');
  for (const c of vectors.cases) {
    const o = {pins: vectors.pins, now: c.now, jar: new Uint8Array(Buffer.from(c.jar_b64, 'base64')), uuid: c.player_uuid, mc: c.mc, loader: c.loader_version, lastSeq: c.last_seq};
    if (c.loader_jar_b64) { o.loaderJar = new Uint8Array(Buffer.from(c.loader_jar_b64, 'base64')); o.loaders = vectors.loaders; }
    if (c.source_tag) o.sourceTag = c.source_tag;
    if (c.natives_b64) o.nativesFiles = Object.fromEntries(Object.entries(c.natives_b64).map(([p, b]) => [p, b === null ? null : new Uint8Array(Buffer.from(b, 'base64'))]));
    if (c.native_file_b64) o.localNative = new Uint8Array(Buffer.from(c.native_file_b64, 'base64'));
    const rep = await RV.verify(Buffer.from(c.manifest, 'utf8'), c.sig, Buffer.from(c.proof, 'utf8'), o);
    out[c.name] = {kind: rep.kind, steps: Object.fromEntries(rep.steps.map(s => [s.id, s.status]))};
  }
  process.stdout.write(JSON.stringify(out));
})().catch(e => { console.error(e); process.exit(1); });
