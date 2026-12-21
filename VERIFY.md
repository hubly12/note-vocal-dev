# NoteVocal 개발 릴리스를 직접 확인하기 (Verifying a release by hand)

릴리스는 `https://noteblock.kr/dev/notevocal/` 아래 네 파일이에요: `manifest.json`, `manifest.json.sig`, `manifest.proof.json`, `notevocal-module-<버전>.jar`.
확인은 위에서 아래로, 앞 단계가 통과해야 뒤 단계가 의미 있어요. 같은 확인을 자동으로 해 주는 것: 브라우저 페이지
<https://noteblock.kr/dev/notevocal/verify.html>, `python tools/devchannel/verify_release.py`.
(The release is four files in that folder. The steps below are the same checks the game, the browser page and `verify_release.py` make.)

필요한 것: `ssh-keygen`(OpenSSH 8.0+), `openssl`(3.x), `sha256sum`, `jq`, `xxd`, `base64`, 파이썬 3 (머클 계산 한 단계만).
고정 키는 이 저장소의 `config/devchannel/pins.json`에 있어요 (아래 값은 거기서 꺼내요). 키를 이 저장소에서만 믿지 말고,
소유자가 알려 준 지문과도 비교하세요: 서명 키 지문은 게임 안 "공개 정보"와 첫 실행 화면에도 나와요.

```sh
mkdir rel && cd rel
B=https://noteblock.kr/dev/notevocal
curl -fsSO $B/manifest.json -O $B/manifest.json.sig -O $B/manifest.proof.json
PINS=../config/devchannel/pins.json
```

## 1. 서명: 소유자의 YubiKey가 이 manifest.json을 서명했나요

```sh
# allowed_signers: 고정된 서명 키 한 줄 (이름은 아무거나, 네임스페이스는 notevocal-dev로 제한)
for i in $(jq -r '.signers[].id' $PINS); do
  echo "notevocal-$i namespaces=\"notevocal-dev\" $(jq -r --arg i $i '.signers[]|select(.id==$i)|.type+" "+.key' $PINS)"
done > allowed_signers
ssh-keygen -Y verify -f allowed_signers -I notevocal-primary -n notevocal-dev -s manifest.json.sig < manifest.json
# -> Good "notevocal-dev" signature for notevocal-primary with ED25519-SK key SHA256:...
```

**주의: `ssh-keygen -Y verify`는 터치(UP)·PIN(UV) 플래그를 요구하지 않아요** (OpenSSH 10.0에서 확인: 플래그가 꺼진 서명도 "Good"). 그래서 플래그를 직접 봐요.
서명 파일 맨 끝 5바이트가 `플래그 1바이트 + 카운터 4바이트`예요:

```sh
sed '1d;$d' manifest.json.sig | tr -d '\r\n' | base64 -d | tail -c 5 | od -An -tx1
#  05 00 00 00 07    -> 플래그 0x05 = 터치(0x01) + PIN(0x04). 0x01 비트와 0x04 비트가 둘 다 있어야 해요.
```

서명하는 키의 `application`은 공개키 안에 들어 있어요(`ssh:notevocal-dev`). `pins.json`의 `application` 값과 같은 키만 허용했으니 위 `allowed_signers`가 그걸 보장해요.

## 2. 감사 기록 증명: 이 manifest가 공개 기록에 남았나요

2a. manifest의 SHA-256이 기록에 들어 있는지:

```sh
P=manifest.proof.json
jq -j .record.body_jcs $P > record.jcs; jq -j .checkpoint.body_jcs $P > ckpt.jcs; jq -j .cosig.body_jcs $P > cosig.jcs
sha256sum manifest.json                       # 아래 세 값이 모두 이 값이어야 해요
jq -r .manifest_sha256 $P
jq -r .data.manifest_sha256 record.jcs
jq -r '.stream,.event,.key_id,.data.channel,.data.manifest_seq' record.jcs    # devrelease release <pins의 streamKey.key_id> notevocal-dev <manifest의 seq>
```

2b. 세 서명 (Ed25519, 메시지 = `문맥 문자열 0x00 SHA-256(본문)`; 공개키는 pins.json의 `audit`):

```sh
verify() {  # <문맥> <본문 파일> <서명 base64> <공개키 base64>
  { printf '%s\0' "$1"; sha256sum "$2" | cut -d' ' -f1 | xxd -r -p; } > msg.bin
  { printf '\x30\x2a\x30\x05\x06\x03\x2b\x65\x70\x03\x21\x00'; echo "$4" | base64 -d; } > pub.der
  openssl pkey -pubin -inform DER -in pub.der -out pub.pem
  echo "$3" | base64 -d > sig.bin
  openssl pkeyutl -verify -pubin -inkey pub.pem -rawin -in msg.bin -sigfile sig.bin
}
verify mcvps-audit/1/record     record.jcs "$(jq -r .record.sig $P)"     "$(jq -r .audit.streamKey.pub $PINS)"
verify mcvps-audit/1/checkpoint ckpt.jcs   "$(jq -r .checkpoint.sig $P)" "$(jq -r '.audit.collector[0].pub' $PINS)"
verify mcvps-audit/1/cosig      cosig.jcs  "$(jq -r .cosig.sig $P)"      "$(jq -r '.audit.witness[0].pub' $PINS)"
# 셋 다 "Signature Verified Successfully". 체크포인트 key_id와 cosig key_id가 pins.json의 collector / witness key_id와 같은지도 봐요.
jq -r .key_id ckpt.jcs cosig.jcs
```

2c. 머클 증명: 기록이 체크포인트의 루트에 들어 있는지 (RFC 9162 2.1.3.2):

```sh
python3 - <<'PY'
import hashlib, json
h = lambda b: hashlib.sha256(b).digest()
p = json.load(open("manifest.proof.json")); inc = p["inclusion"]
rec = open("record.jcs", "rb").read(); ck = json.load(open("ckpt.jcs")); rj = json.loads(rec)
fn, sn, r = inc["index"], inc["size"] - 1, h(b"\x00" + h(rec))
for q in map(bytes.fromhex, inc["path"]):
    assert sn
    if fn & 1 or fn == sn:
        r = h(b"\x01" + q + r)
        while not fn & 1 and fn: fn >>= 1; sn >>= 1
    else: r = h(b"\x01" + r + q)
    fn >>= 1; sn >>= 1
assert sn == 0
e = next(e for e in ck["streams"] if e["stream"] == rj["stream"] and e["boot"] == rj["boot"])
assert e["root"] == r.hex() and e["from"] <= rj["seq"] <= e["to"] and rj["seq"] - e["from"] == inc["index"] and e["to"] - e["from"] + 1 == inc["size"]
print("record is in checkpoint", ck["id"], "root", r.hex())
PY
```

2d. 체크포인트가 공개 기록에도 있는지 (선택, 증인이 공개하는 원본): `https://files.noteblock.kr/audit/log/<체크포인트 날짜 UTC>.jsonl`에서
`"id":<체크포인트 번호>`인 줄의 `hash`가 `sha256sum ckpt.jcs`와 같아야 해요. 감사 키 목록 자체의 고정 방법은 `https://noteblock.kr/verify`와
`https://github.com/hubly12/noteblock-audit-keys`를 보세요 (DNS TXT `_audit-keys.noteblock.kr`).

## 3. 릴리스 규칙

```sh
jq '{seq, issued, expires, revoked, mc, loader, notes, testers: (.allow_hashed.sha256|length), module}' manifest.json   # notes = 릴리스 노트, loader.min = 필요한 로더, revoked = 철회된 순번
date -u +%FT%TZ        # expires보다 앞이어야 하고, expires - issued <= 30일, seq가 revoked에 없어야 해요
jq -r '(has("allow") and has("allow_hashed")) or ((has("allow")|not) and (has("allow_hashed")|not))' manifest.json   # false여야 해요: 둘 중 정확히 하나
```

**테스터 목록은 UUID가 아니라 솔트 해시예요** (로더 0.2.2부터): `allow_hashed = {"salt": "<소문자 16진수 32자>", "sha256": [정렬된 소문자 16진수 64자, ...]}`.
항목은 `SHA-256( UTF-8("notevocal-dev-tester/v1\n" + salt + "\n" + uuid) )`이고 uuid는 소문자와 대시 형식이에요. manifest마다 새 솔트를 쓰고 목록은 정렬돼 있어서,
manifest만 봐서는 누가 테스터인지, 릴리스 사이에 누가 늘고 줄었는지 알 수 없어요. 내 계정이 목록에 있는지는 내 컴퓨터에서 이렇게 확인해요 (UUID는 어디로도 가지 않아요):

```sh
UUID=00000000-0000-4000-8000-000000000000     # 내 UUID (소문자, 대시)
SALT=$(jq -r .allow_hashed.salt manifest.json)
H=$(printf 'notevocal-dev-tester/v1\n%s\n%s' "$SALT" "$UUID" | sha256sum | cut -d' ' -f1)
jq -r '.allow_hashed.sha256[]' manifest.json | grep -qx "$H" && echo "목록에 있어요" || echo "목록에 없어요"
```

(옛 형식 `allow`는 UUID 목록이에요. 로더 0.2.2는 옛 형식도 읽지만 새 릴리스는 쓰지 않아요. `allow`와 `allow_hashed`가 둘 다 있거나 둘 다 없는 manifest는 거부돼요.)

## 4. 모듈 파일

```sh
curl -fsSO $B/$(jq -r .module.url manifest.json)
sha256sum notevocal-module-*.jar; jq -r .module.sha256 manifest.json      # 같아야 해요
stat -c %s notevocal-module-*.jar; jq -r .module.size manifest.json       # 같아야 해요
```

## 4-2. 네이티브 파일 (manifest에 `natives`가 있을 때, 로더 0.3.0부터)

서명된 manifest에 `natives`가 있으면 그 릴리스는 소리 엔진(네이티브 바이너리)도 함께 바꿔요. 이 항목도 서명과 감사 기록이 감싸므로, 파일마다 크기와 SHA-256이 manifest에 박혀 있어요:
`natives = {"version": "...", "abi": 1, "files": {"windows-x86_64" | "linux-x86_64" | "macos-aarch64" | "macos-x86_64": {"url": "<파일 이름>", "size": n, "sha256": "<16진수>"}}}`.
네 플랫폼 키만 허용되고(그 밖의 키, `abi` 없음, 경로가 든 `url`은 거부), `natives`가 있는 릴리스는 `loader.min`이 0.3.0 이상이어야 해요(그보다 낮으면 거부).

```sh
jq '.natives' manifest.json
for P in $(jq -r '.natives.files | keys[]' manifest.json); do
  F=$(jq -r ".natives.files[\"$P\"].url" manifest.json); curl -fsSO $B/$F
  echo "$P  $(sha256sum $F | cut -d' ' -f1)  $(stat -c %s $F)"; jq -r ".natives.files[\"$P\"] | \"      manifest: \(.sha256)  \(.size)\"" manifest.json    # 같아야 해요
done
```

`verify_release.py`는 기본으로 목록의 모든 플랫폼 파일을 받아 확인해요(`--native-platform windows-x86_64`처럼 하나만 고를 수도 있고, `--native-file <내 파일>`은 내가 가진 파일이 어느 플랫폼 항목과 같은 바이트인지 알려 줘요).
브라우저 페이지는 기본으로 내 플랫폼의 파일만 받고(상자를 켜면 네 개 모두), "내가 가진 네이티브 파일"로 같은 비교를 해요.

**네이티브는 모듈과 달라요.** 소스가 비공개라서 이 저장소의 소스로 **다시 빌드해 비교할 수 없고**, 로더가 모듈에 하는 바이트코드 검사도 **받지 않아요**. 확인할 수 있는 것은 "소유자가 서명한 바로 그 바이트"라는 사실뿐이에요. 그래서 테스터는 모듈 동의와 **별도로** 네이티브를 받겠다고 동의해야 하고, 거절하면 로더에 든 내장 엔진을 그대로 써요.

## 5. 소스와 같은지 (태그 확인과 재현 빌드)

`manifest.json`의 `module.source`가 이 저장소와 커밋을 가리켜요. 먼저 그 커밋이 공개 저장소의 모듈 태그와 같은지 봐요:

```sh
V=$(jq -r .module.version manifest.json)
git ls-remote https://github.com/hubly12/note-vocal-dev "refs/tags/notevocal-module-$V"   # 첫 열 = 아래 값이어야 해요
jq -r .module.source.commit manifest.json
```

(브라우저 페이지와 `verify_release.py --online`은 같은 확인을 GitHub API로 해요.) 그 커밋을 받아 `BUILD.md`대로 빌드한 모듈의 SHA-256이 위 값과 같으면, 서명된 파일이 공개된 소스에서 나왔다는 뜻이에요.
(Same bytes as the build from `module.source`'s commit: see `BUILD.md`.)

## 6. 내가 설치한 로더 jar가 공식 파일인지

테스터는 로더 jar를 손으로 설치해요. 공식 로더 목록(버전별 SHA-256)은 이 저장소의 `config/devchannel/loaders.json`이에요:

```sh
sha256sum "$HOME/.minecraft/mods/note-vocal-dev-"*.jar        # 내 파일 (경로는 내 설치 위치에 맞게)
jq -r '.loaders[] | .version + "  " + .sha256' config/devchannel/loaders.json
jq -r .loader.min manifest.json                               # 내 로더 버전이 이 값 이상이어야 해요
```

내 파일의 해시가 목록의 어느 줄과 같으면 그 버전의 공식 로더예요 (바이트까지 같아요). 목록에 없으면 공식 로더가 아니에요.
`python tools/devchannel/verify_release.py --loader-jar <내 로더 jar>`와 브라우저 페이지의 "내가 설치한 개발 로더 jar"가 같은 확인을 해요.

## 이 확인이 말해 주는 것과 아닌 것

- 말해 줘요: 소유자의 YubiKey가 서명했고, 서명 사실이 되돌릴 수 없는 공개 기록에 남았고, 받은 파일이 서명된 값과 같고, 소스와 같은 바이트예요.
- 말해 주지 않아요: 소스가 안전하다는 것. 코드는 읽고 판단하세요. 모듈은 게임 안에서 파일·네트워크·프로세스를 쓸 수 없도록 로더가 바이트코드를 검사하지만(README), 네이티브 소리 엔진은 바이너리로만 들어 있어요(`natives/`와 서명된 릴리스의 `natives`: 다시 빌드할 수 없고 바이트코드 검사도 없어요, 4-2).
