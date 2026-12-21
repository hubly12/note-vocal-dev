# NoteVocal 개발 채널 (note-vocal-dev)

**이 저장소는 검토와 검증을 위해 소스를 공개한 것이고, 사용·복제·재배포를 허락하는 라이선스가 아니에요. (Source available for review and verification; no license granted.)**

## 이게 뭐예요

NoteVocal은 노트 블록이 가사를 노래하게 하는 Minecraft(Fabric) 클라이언트 모드예요. 이 저장소는 그중 **개발 채널**의 소스예요:
게임을 끄지 않고 새 코드를 받아 바꿔 끼우는 개발용 빌드(로더 + 모듈)와, 그 릴리스를 누구나 확인하는 도구예요. 일반 배포본(릴리스 jar)은 이 기능이 전혀 없고, 이 저장소의 것이 아니에요.

- **로더** `note-vocal-dev-<버전>+mc<마크>.jar` (모드 ID `notevocal-dev`): Fabric 훅, 믹스인, 소리 엔진(네이티브), 업데이터, 서명·증명 검증, 모듈 클래스 로더, 동의 화면과 "공개 정보" 화면. 자주 안 바뀌어요.
- **모듈** `notevocal-module-<버전>.jar`: 기능 코드(화면, 가사 시트, 세션 로직, 패킷 처리). 로더가 서명을 확인한 뒤 게임 중에 바꿔 끼워요.
- 릴리스는 소유자의 **YubiKey로 서명**되고, 서명 사실이 **공개 감사 기록**(<https://noteblock.kr/verify>, <https://github.com/hubly12/noteblock-audit-keys>)에 남아요. 테스터 명단은 서명된 `manifest.json` 안에 솔트 해시로만 들어 있어요.

## 구성

| 경로 | 내용 |
|---|---|
| `mods/note-vocal-fabric/` | 로더와 모듈의 Java 소스, Gradle 빌드 (`BUILD.md`) |
| `natives/` | 소리 엔진 바이너리(Windows, Linux, macOS 2종)와 `SHA256SUMS`. 소스는 비공개 (아래) |
| `config/devchannel/loaders.json` | 공식 로더 jar 목록(버전별 SHA-256) |
| `config/devchannel/pins.json` | 로더가 믿는 공개키: 서명 키(YubiKey)와 감사 기록 키(수집기, 증인, 릴리스 기록 키). 비밀 없음 |
| `tools/devchannel/verify_release.py` | 릴리스 확인 도구 (파이썬 3, 표준 라이브러리만; `cryptography`가 있으면 그걸 써요) |
| `web/` | 브라우저 확인 페이지의 소스 (`verify-release.js`, 감사 페이지의 `verify.js` 위에서 돌아요) |
| `tools/devchannel/test-vectors/devchannel.json` | 모든 확인기(자바 로더, 파이썬, 브라우저)가 같은 판정을 내야 하는 시험 자료 (시험용 키, 배포 안 함) |
| `VERIFY.md` | OpenSSL·ssh-keygen으로 직접 확인하는 법 |

## 릴리스 확인하기

1. **브라우저**: <https://noteblock.kr/dev/notevocal/verify.html>: 지금 올라 있는 릴리스를 게임과 같은 순서로 확인해요. 파일은 어디에도 올라가지 않아요.
2. **명령줄**: `python tools/devchannel/verify_release.py` (옵션: `--online` 감사 키를 DNS TXT와, 소스 태그를 GitHub와 비교, `--jar 내가_빌드한.jar` 모듈 비교, `--loader-jar 내가_설치한_로더.jar` 공식 로더인지 확인, `--uuid`, `--dir`, `--json`).
3. **손으로**: `VERIFY.md` (ssh-keygen, openssl, sha256sum만으로).

세 가지는 같은 시험 자료로 같은 판정을 내는지 시험돼요 (`python tools/devchannel/test_verifiers.py`).

## 내가 빌드해서 릴리스와 비교하기

`BUILD.md`의 JDK와 명령으로 모듈을 빌드하고 SHA-256을 릴리스의 `module.sha256`과 비교해요. 같으면 서명된 파일이 이 소스에서 나온 바이트예요.
릴리스의 `manifest.json`에 `module.source`(저장소와 커밋)가 있어요. 모듈 버전마다 이 저장소에 태그 `notevocal-module-<버전>`이 있어요.
로더의 해시와 네이티브 엔진은 `natives/SHA256SUMS`와 `BUILD.md`를 보세요.

## 무엇에 연결하고 무엇을 보내나요 (게임 안 "공개 정보" 화면과 같은 내용)

- **연결**: 로더는 `https://noteblock.kr/dev/notevocal/` 에서만 파일을 받아요 (https만, 리다이렉트 따라가지 않음). 파일: `manifest.json`, `manifest.json.sig`, `manifest.proof.json`, 새 릴리스가 있을 때 모듈 jar. 게임을 켜 둔 동안 10분마다, 그리고 "지금 확인"을 누를 때 확인해요. 그 밖에 로더가 따로 연결하는 곳은 없어요.
- **보내는 것**: 일반 HTTPS GET. 본문 없음, 쿠키·토큰·계정 이름·UUID 없음. 직접 붙이는 헤더는 `User-Agent: notevocal-dev-loader` 하나예요. noteblock.kr 앞단의 Cloudflare는 모든 접속의 IP 주소·시각·받은 파일을 처리하고, 우리는 대시보드의 집계 통계만 봐요(요청별 IP 목록은 받지 않아요). 우리 사이트 서버는 요청별 접속 기록(액세스 로그)을 남기지 않고, 개발 채널 파일을 받을 때 IP나 시각을 저장하지 않아요(사이트는 모드와 무관하게 두 곳에서만 IP를 메모리 안에서 해시로 잠깐 써요: 예전 주소 yax0.cc에서 넘어오는 로그인 일회용 링크와 인증 코드 시도 횟수 제한; 저장하지 않아요). 테스터 명단은 UUID가 아니라 매 릴리스마다 새 솔트를 쓴 SHA-256 해시 목록(`allow_hashed`)이고, 내 계정이 목록에 있는지는 내 컴퓨터에서 내 UUID를 해시해 비교해요(아무것도 보내지 않아요).
- **게임 서버와의 통신**: 모드 전용 통로 `notevocal:*` 로만 해요 (`hello`, `query`, `edit`, `voice_edit`, `voice_delete`, 받는 것은 `hello`, `voices`, `sing`, `blocks`, `result`, `cleared`). 서버가 보낸 가사·목소리 정보를 쓰고, 고친 노트 블록의 좌표와 가사 정보를 보내요.
- **쓰는 파일**: 게임 폴더의 `notevocal-dev/`(상태, 받은 모듈, 받은 manifest·서명·증명), `.cache/note-vocal/`(소리 엔진 라이브러리와 소리 캐시), `config/notevocal*`(설정, 가사 시트).
- **모듈이 못 하는 일**: 로더는 모듈을 불러오기 전에 모든 클래스의 바이트코드를 검사해요. 파일·네트워크·프로세스·리플렉션·클래스 로더·네이티브 호출·스레드 생성·Fabric/Mixin·로그인 정보에 닿는 모듈은 시작되지 않아요 (`ModuleScanner`). 소스: `mods/note-vocal-fabric/src/dev/java/kr/noteblock/notevocal/dev/`.
- 동의 전에는 아무것도 받지 않아요. 첫 실행 화면에서 동의해야 해요.

## 네이티브 엔진

소리를 만드는 엔진은 Rust로 쓰였고 [CHIMERA](https://github.com/jamesondh/chimera-vocal-synth)(MIT) 위에 있어요. **소스는 비공개**이고, 빌드된 바이너리가 `natives/`에 있어요. 이 바이너리들은 로더 jar 안에 그대로 들어가고, SHA-256이 `natives/SHA256SUMS`에 있어요 (`sha256sum -c natives/SHA256SUMS`).
로더에는 내장 엔진이 들어 있어요. 로더 0.3.0부터는 서명된 릴리스가 새 엔진을 **네이티브 파일**로 담을 수도 있어요(manifest의 `natives`: 플랫폼별 파일의 크기와 SHA-256, 소유자의 YubiKey 서명과 감사 기록이 같이 감싸요). 그래도 다음은 분명히 해 두어요:

- 네이티브는 **이 저장소의 소스에서 다시 빌드해 비교할 수 없어요** (소스 비공개). 확인할 수 있는 것은 서명된 SHA-256과 같은 바이트인지 뿐이에요 (`VERIFY.md` 4-2).
- 로더가 모듈에 하는 바이트코드 검사는 네이티브에는 **없어요**. 네이티브 코드는 게임 프로세스 안에서 PC 전체의 권한으로 실행돼요.
- 그래서 테스터는 모듈 동의와 **별도로** 네이티브 동의를 해요. 받지 않기를 고르면 로더의 내장 엔진을 써요.

## 릴리스하지 않은 태그

`notevocal-loader-0.3.0`은 **한 번도 배포하지 않았어요**: 그 빌드는 Windows 내장 네이티브 파일 이름이 잘못돼(`note_vocal_cur.dll`, 로더는 `note_vocal.dll`을 찾아요) 내장 엔진을 못 찾았어요. 태그는 옮기지 않고 그대로 두고, 고친 로더는 0.3.1로 내요. 공식 로더 목록(`config/devchannel/loaders.json`)에도 0.3.0은 없어요.

## English, short

NoteVocal is a Fabric client mod that makes note blocks sing lyrics. This repository is the source of its *dev channel*: a loader and a hot-swappable module, delivered from `https://noteblock.kr/dev/notevocal/` and signed with the owner's YubiKey; every signature is also recorded in a public, witnessed audit log. Anyone can verify a release in the browser (<https://noteblock.kr/dev/notevocal/verify.html>), with `tools/devchannel/verify_release.py`, or by hand (`VERIFY.md`), and can rebuild the module (`BUILD.md`) and compare its SHA-256 with the manifest. The loader fetches only that one origin over HTTPS GET with no identifying payload, and scans each module's bytecode for file, network, process and reflection access before loading it. The native sound engine is closed source; its binaries and hashes are in `natives/`. **Source available for review and verification; no license granted.**
