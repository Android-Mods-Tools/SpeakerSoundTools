# Speaker Sound Tools

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/SpeakerSoundTools/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](README.md) · English · [한국어](docs/README.ko.md) · [简体中文](docs/README.zh-CN.md) · [繁體中文](docs/README.zh-TW.md) · [Русский](docs/README.ru.md) · [Português (Brasil)](docs/README.pt-BR.md) · [Bahasa Indonesia](docs/README.id.md) · [Türkçe](docs/README.tr.md) · [Español](docs/README.es.md)

[GitHub Releases](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases) · [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager)

An Xposed module that lets you toggle **Use audio effects** in the stock Dolby Atmos settings while using the built-in speaker on supported arrows devices. Requires Android 16 (API 36) or later and a libxposed API 102 framework such as Vector.

## Usage

1. Download the APK from GitHub Releases and install it. You can also install and update the module through Android Mods Manager.
2. Enable Speaker Sound Tools in Vector and add the Dolby Atmos settings app (`com.motorola.dolby.dolbyui`) to its scope. On first setup, reopen the Dolby Atmos settings app.
3. Turn on **Allow Dolby toggle on built-in speaker** in Speaker Sound Tools. Toggle Dolby on or off from the stock Dolby Atmos screen.

**Keep Custom profile** is enabled by default. It keeps your selected Custom profile when Dolby Atmos loads default settings for the built-in speaker. You can edit the profile in the stock **Dolby Atmos → Settings** screen.

## DexKit cache and crash protection

- **Cache warm-up** — When Speaker Sound Tools connects to Vector, it uses DexKit in the background to identify hook targets for each feature in the Dolby Atmos settings app. It saves the results for each combination of target APK and module version and reuses them on subsequent launches to avoid repeated scans.
- **Crash protection** — The module automatically pauses its hooks if the Dolby Atmos settings app repeatedly fails to start. Speaker Sound Tools receives the protection status from the settings app through the Direct Boot–aware `GuardStatusProvider` and displays a warning while hooks are paused.
- **Resuming hooks** — In Speaker Sound Tools, tap **Reset crash protection**, then select **Reset** to confirm. If Dolby Atmos settings is running, the module tries to resume hooks immediately. Reopen the settings screen if needed. Updating the module, the Dolby Atmos settings app, or the OS build also clears the block automatically.

## Supported languages

The app supports 10 languages:

- English / 日本語 / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

It supports Android 13+ per-app language settings (`locales_config.xml`), allowing you to choose the display language per app in Android Settings.

## Compatibility and license

- **Tested device** — Verified on arrows Alpha M08 running Android 16. See the [implementation notes (Japanese)](docs/implementation.md) for details.
- **Release build** — Built with `minSdk 36`, `targetSdk 36`, and `compileSdk 37.2`. The APK targets only `arm64-v8a` and includes only the 10 supported language resources. It uses R8 to shrink code and resources, excludes unnecessary metadata, and stores JNI libraries uncompressed in the APK.
- **Interface and licenses** — The app uses Material 3 and automatically applies Dynamic Color on supported devices. Tap **Open-source licenses** to view each license in full screen, then tap **Copy** to copy its text. This project is licensed under the [MIT License](LICENSE).

## Support development

If this project helps you, consider supporting my work on [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Support development](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
