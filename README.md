# 휙 (Hwik)

안드로이드 폰과 맥 사이에서 파일을 휙 보내는 앱입니다. 같은 Wi-Fi에 있으면 서버를 거치지 않고 기기끼리 직접, 암호화해서 전송합니다.

[LocalSend](https://github.com/localsend/localsend)를 포크해 Kotlin Multiplatform과 Compose Multiplatform으로 다시 만들었습니다. LocalSend 프로토콜 v2.2를 그대로 쓰므로 LocalSend가 설치된 기기와도 주고받을 수 있습니다.

## 할 수 있는 것

- 같은 네트워크의 기기를 자동으로 찾기 (멀티캐스트가 막힌 공유기에서는 같은 대역의 주소를 확인)
- 안드로이드의 공유 메뉴에서 사진, 파일, 링크 바로 보내기
- 맥 창에 파일이나 폴더를 끌어다 놓아 보내기
- 창을 닫아도 맥 메뉴 막대에서 계속 받기
- 즐겨찾기한 기기가 보낸 파일은 묻지 않고 받기
- 모든 파일의 크기와 SHA-256을 확인하고, 다르면 저장하지 않기

폰에서 파일을 받으려면 앱을 열어 두어야 합니다.

## 지원하지 않는 것

LocalSend의 기능 중 다음은 없습니다.

- PIN, 링크로 공유하기, 인터넷을 통한 전송
- 암호화(HTTPS)를 끈 LocalSend 기기와의 통신
- iOS, Windows, Linux

## 설치

JDK 21과 Android SDK가 필요합니다.

**맥** (macOS 13 이상, Apple Silicon)

```bash
./gradlew :desktopApp:packageDmg
open desktopApp/build/compose/binaries/main/dmg/Hwik-1.0.0.dmg
```

처음 실행할 때 로컬 네트워크 접근을 허용해야 기기를 찾을 수 있습니다.

**안드로이드** (Android 10 이상)

```bash
./gradlew :androidApp:installRelease
```

릴리스 빌드는 이 컴퓨터의 디버그 키로 서명됩니다. 다른 컴퓨터에서 만든 빌드로 업데이트하려면 앱을 지우고 다시 설치해야 합니다.

## 구조

| 모듈 | 내용 |
| --- | --- |
| `shared/commonMain` | 프로토콜 메시지, 화면 상태, Compose UI |
| `shared/jvmCommonMain` | 기기 탐색, HTTPS 서버와 클라이언트, 송수신 (안드로이드와 맥 공용) |
| `androidApp` | 공유 메뉴, MediaStore 저장, 전송 서비스 |
| `desktopApp` | 맥 창과 메뉴 막대, dmg 패키징 |

테스트는 `./gradlew :shared:jvmTest`로 실행합니다.

## 라이선스

[Apache License 2.0](LICENSE)

이 저장소는 [LocalSend](https://github.com/localsend/localsend)(Copyright 2022-2026 Tien Nam Do)의 파생 저작물입니다. 원본의 Flutter와 Rust 코드를 모두 걷어내고 Kotlin으로 새로 작성했으며, 프로토콜 처리는 원본의 `packages/core`를 참고했습니다. LocalSend 프로젝트와는 관련이 없습니다.
