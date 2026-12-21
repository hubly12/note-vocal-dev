# 모듈을 직접 빌드해서 릴리스와 비교하기 (Rebuilding a release)

모듈 jar는 소스만으로 **같은 바이트로** 다시 만들어져요 (두 개의 서로 다른 폴더에서 같은 커밋으로 빌드해 확인했어요). 그래서 릴리스의
`module.sha256`과 내가 빌드한 jar의 SHA-256이 같으면, 서명된 파일이 이 소스에서 나온 것이에요.

## 준비

- **JDK 25** (Oracle JDK 25.0.5로 확인; Gradle 도구 체인이 25를 요구하고 `javac --release 25`로 컴파일해요). 다른 배포판도 같은 바이트가 나와야 하지만 확인한 건 위 버전이에요.
- Gradle은 저장소의 래퍼(`gradlew`)를 써요. 인터넷이 필요해요(Minecraft, Fabric, 의존성).
- 소스는 릴리스 `manifest.json`의 `module.source.commit`이에요. 모듈 버전마다 태그 `notevocal-module-<버전>`도 있어요.

```sh
git clone https://github.com/hubly12/note-vocal-dev && cd note-vocal-dev
git checkout notevocal-module-0.6.0-dev.2          # 또는 manifest의 module.source.commit
cd mods/note-vocal-fabric
./gradlew --no-daemon clean moduleJar              # 모듈만: build/libs/notevocal-module-<버전>.jar
sha256sum build/libs/notevocal-module-*.jar        # = 릴리스의 module.sha256 (브라우저 페이지나 verify_release.py --jar 로도 비교)
```

`python tools/devchannel/verify_release.py --jar mods/note-vocal-fabric/build/libs/notevocal-module-<버전>.jar` 는 같은 비교를 해서 `내가 빌드한 파일과 비교` 단계에 PASS/FAIL로 보여 줘요.

## 로더까지 빌드하기

```sh
./gradlew --no-daemon clean devJars      # 로더 + 모듈
```

로더 `note-vocal-dev-<버전>+mc26.4.jar`는 `natives/`의 **미리 빌드된** 네이티브 엔진을 그대로 담아요 (`build.gradle`의 기본값이 `../../natives`예요;
다른 곳이면 `-PnativesDir=<폴더>`와 `-PnativeDll=<note_vocal.dll>`). 엔진은 이 소스에서 빌드되지 않는 **입력**이고(소스 비공개), SHA-256은 `natives/SHA256SUMS`에 있어요:
`sha256sum -c natives/SHA256SUMS` (저장소 루트에서). 그래서 로더 jar는 모듈과 달리 "엔진 바이너리를 믿는다"는 전제가 들어가요.
빌드하면 버전과 SHA-256은 로더 jar 안에서도 확인돼요(`natives/…`).
**재현하는 입력**: 로더 jar의 해시는 소스와 `natives/`의 파일(= 테스터가 받은 로더 jar에서 꺼낸 내장 엔진)이 같을 때 같아요. 이 저장소에서 `./gradlew clean devJars`만 하면 기본값(`../../natives`)이 그 입력이에요. 소유자의 PC에서는 같은 파일을 `-PnativeDll=<note_vocal.dll> -PnativesDir=<폴더>`로 줘서 만들어요(폴더 안은 `<os>-<arch>/<라이브러리 파일>`). 로더 0.3.0의 내장 엔진은 0.2.x와 같은 파일이에요.
서명된 릴리스의 `natives`(0.3.0부터)는 로더 jar에 들어가지 않고 따로 받는 파일이라 이 빌드와 무관해요(`VERIFY.md` 4-2).

참고: `natives/windows-x86_64/note_vocal.dll` 안에는 만든 PC의 빌드 경로(`C:\Users\win10\.cargo\…`, 윈도 계정 이름)가 남아 있어요. 이미 테스터에게 배포된 바이너리와 같은 파일이라 그대로 공개해요. 다음 엔진 빌드부터는 경로를 지워서(`--remap-path-prefix`) 내요.

## 왜 같은 바이트가 나오나요

`build.gradle`의 `repack`이 모든 jar를 이름순으로 다시 묶고, 항목 시간을 2000-01-01로 고정하고, JSON을 정규화하고, 디버그 경로를 넣지 않아요 (`-g:source,lines`).
모듈 jar에는 네이티브가 들어가지 않아서 그 바이트는 소스와 JDK에만 달려 있어요.

## 시험

```sh
./gradlew --no-daemon test           # 단위 시험 (엔진 시험은 natives/의 DLL이 있으면 실제 엔진으로 돌아요)
python tools/devchannel/test_verifiers.py
```
