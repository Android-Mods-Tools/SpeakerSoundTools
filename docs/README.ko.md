# Speaker Sound Tools

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/SpeakerSoundTools/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · 한국어 · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

[GitHub Releases](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases) · [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager)

지원되는 arrows 기기에서 내장 스피커를 사용하는 동안에도 순정 Dolby Atmos 설정 화면에서 **오디오 효과 사용**을 켜거나 끌 수 있게 해 주는 Xposed 모듈입니다. Android 16(API 36) 이상과 Vector 같은 libxposed API 102 프레임워크가 필요합니다.

## 사용 방법

1. GitHub Releases에서 APK를 다운로드해 설치합니다. Android Mods Manager를 통해서도 설치 및 업데이트할 수 있습니다.
2. Vector에서 Speaker Sound Tools를 활성화하고 Dolby Atmos 설정 앱(`com.motorola.dolby.dolbyui`)을 범위에 추가합니다. 처음 설정할 때는 Dolby Atmos 설정 앱을 다시 열어 주세요.
3. Speaker Sound Tools에서 **내장 스피커에서 Dolby 전환 허용**을 켭니다. Dolby 켜기/끄기는 순정 Dolby Atmos 설정 화면에서 전환합니다.

**사용자 지정 프로필 유지**는 기본적으로 켜져 있습니다. Dolby Atmos가 내장 스피커용 기본 설정을 불러올 때 선택한 사용자 지정 프로필을 유지합니다. 프로필 편집은 순정 **Dolby Atmos → 설정** 화면에서 할 수 있습니다.

## DexKit 캐시 및 충돌 보호

- **캐시 사전 생성** — Speaker Sound Tools가 Vector에 연결되면 백그라운드에서 DexKit을 사용해 Dolby Atmos 설정 앱 내부의 기능별 훅 대상을 식별합니다. 결과는 대상 APK와 모듈 버전의 조합별로 저장되며, 이후 실행 시 캐시를 재사용해 반복 분석을 줄입니다.
- **충돌 보호** — Dolby Atmos 설정 앱의 시작이 반복적으로 실패하면 모듈이 자동으로 훅을 일시 중지합니다. Speaker Sound Tools는 Direct Boot를 지원하는 `GuardStatusProvider`를 통해 설정 앱의 보호 상태를 받아 훅이 일시 중지된 동안 경고를 표시합니다.
- **훅 재개** — Speaker Sound Tools에서 **충돌 보호 재설정**을 탭한 뒤 확인 창에서 **재설정**을 선택합니다. Dolby Atmos 설정 앱이 실행 중이라면 즉시 훅 재개를 시도합니다. 화면에 반영되지 않으면 설정 화면을 다시 열어 주세요. 모듈, Dolby Atmos 설정 앱, OS 빌드 중 하나가 업데이트되어도 차단이 자동으로 해제됩니다.

## 지원 언어

다음 10개 언어를 지원합니다.

- English / 日本語 / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Android 13 이상의 앱별 언어 설정(`locales_config.xml`)을 지원하므로 기기의 시스템 설정에서 앱 단위로 표시 언어를 변경할 수 있습니다.

## 지원 환경 및 라이선스

- **동작 확인 기기** — arrows Alpha M08(Android 16)에서 동작을 확인했습니다. 자세한 내용은 [구현 문서(일본어)](implementation.md)를 참고하세요.
- **릴리스 빌드** — `minSdk 36`, `targetSdk 36`, `compileSdk 37.2`로 빌드합니다. APK는 `arm64-v8a` 전용이며 지원하는 10개 언어 리소스만 포함합니다. R8로 코드와 리소스를 축소하고 불필요한 메타데이터를 제외하며, JNI 라이브러리는 APK 내부에 비압축 상태로 저장합니다.
- **UI 및 라이선스** — Material 3을 적용했으며 지원 기기에서는 Dynamic Color가 자동으로 적용됩니다. **오픈소스 라이선스**에서 각 라이선스를 전체 화면으로 볼 수 있고 **복사**를 탭해 본문을 복사할 수 있습니다. 이 프로젝트는 [MIT License](../LICENSE)로 배포됩니다.

## 개발 후원하기

이 프로젝트가 도움이 되었다면 [GitHub Sponsors](https://github.com/sponsors/ryuya0124)를 통해 개발을 후원해 주세요.

[![개발 후원하기](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
