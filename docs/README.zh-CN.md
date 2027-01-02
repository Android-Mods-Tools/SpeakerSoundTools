# Speaker Sound Tools

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/SpeakerSoundTools/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · 简体中文 · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

[GitHub Releases](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases) · [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager)

这是一个 Xposed 模块，可让你在受支持的 arrows 设备上使用内置扬声器时，也能在原厂 Dolby Atmos 设置界面中开关**使用音频效果**。需要 Android 16（API 36）及以上版本，以及 Vector 等支持 libxposed API 102 的框架环境。

## 使用方法

1. 从 GitHub Releases 下载并安装 APK。你也可以通过 Android Mods Manager 安装和更新本模块。
2. 在 Vector 中启用 Speaker Sound Tools，并将 Dolby Atmos 设置应用（`com.motorola.dolby.dolbyui`）添加到作用域。首次配置后请重新打开 Dolby Atmos 设置应用。
3. 在 Speaker Sound Tools 中开启**允许内置扬声器切换 Dolby 开关**。之后即可在原厂 Dolby Atmos 设置界面中开关 Dolby。

**保留自定义配置文件**默认处于开启状态。当 Dolby Atmos 加载内置扬声器默认设置时，它会保留你当前选择的自定义配置文件。你可以在原厂的**Dolby Atmos → 设置**中编辑配置文件。

## DexKit 缓存与崩溃保护

- **缓存预热** — 当 Speaker Sound Tools 连接到 Vector 后，会在后台使用 DexKit 按功能定位 Dolby Atmos 设置应用内的 Hook 目标。分析结果会按目标 APK 与模块版本的组合分别保存，下次启动时复用缓存以减少重复扫描。
- **崩溃保护** — 若 Dolby Atmos 设置应用连续启动失败，模块会自动暂停 Hook。Speaker Sound Tools 会通过支持 Direct Boot 的 `GuardStatusProvider` 获取设置应用侧的保护状态，并在暂停期间显示警告提示。
- **恢复 Hook** — 在 Speaker Sound Tools 中点击**重置崩溃保护**，并在确认弹窗中选择**重置**。如果 Dolby Atmos 设置应用正在运行，模块会立即尝试恢复 Hook；若界面未生效，请重新打开设置界面。当模块、Dolby Atmos 设置应用或系统版本任一更新时，拦截也会自动解除。

## 支持语言

本应用支持以下 10 种语言：

- English / 日本語 / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

支持 Android 13 及以上系统的“应用语言”设置（`locales_config.xml`），可在设备的系统设置中为本应用单独指定显示语言。

## 兼容环境与许可协议

- **已验证设备** — 已在 arrows Alpha M08（Android 16）上验证通过。详情请参阅[开发文档（日语）](implementation.md)。
- **正式版构建** — 使用 `minSdk 36`、`targetSdk 36`、`compileSdk 37.2` 构建。APK 仅面向 `arm64-v8a` 架构，且仅打包所支持的 10 种语言资源。启用 R8 缩减代码与资源、移除不必要的元数据，并在 APK 中以未压缩方式存放 JNI 库。
- **界面与许可协议** — 应用采用 Material 3 设计，在受支持的设备上会自动应用 Dynamic Color。点击**开源许可**可全屏查看各项许可协议，点击**复制**即可复制正文。本项目基于 [MIT License](../LICENSE) 开源。

## 支持开发

如果这个项目对你有帮助，欢迎通过 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的开发工作。

[![支持开发](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
