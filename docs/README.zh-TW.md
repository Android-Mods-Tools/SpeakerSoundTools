# Speaker Sound Tools

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/SpeakerSoundTools/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · 繁體中文 · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

[GitHub Releases](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases) · [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager)

這是一款 Xposed 模組，讓你在支援的 arrows 裝置上使用內建喇叭時，仍可在原廠 Dolby Atmos 設定畫面中開關「**使用音效**」。需要 Android 16（API 36）以上版本，以及 Vector 等支援 libxposed API 102 的框架環境。

## 使用方式

1. 從 GitHub Releases 下載並安裝 APK，也可以透過 Android Mods Manager 安裝與更新。
2. 在 Vector 中啟用 Speaker Sound Tools，並將 Dolby Atmos 設定應用程式（`com.motorola.dolby.dolbyui`）加入作用域。首次設定完成後，請重新開啟 Dolby Atmos 設定應用程式。
3. 在 Speaker Sound Tools 中開啟「**允許內建喇叭切換 Dolby 開關**」，接著即可在原廠 Dolby Atmos 設定畫面中切換 Dolby 開關。

「**保留自訂設定檔**」預設為開啟狀態。當 Dolby Atmos 載入內建喇叭的預設設定時，會保留你所選取的自訂設定檔；若要編輯設定檔，請前往原廠的「**Dolby Atmos → 設定**」。

## DexKit 快取與當機保護

- **快取預先產生** — 當 Speaker Sound Tools 連線至 Vector 時，會在背景透過 DexKit 針對各項功能找出 Dolby Atmos 設定應用程式內的 Hook 目標。分析結果會依目標 APK 與模組版本的組合各自儲存，下次啟動時重複利用快取，避免重複掃描。
- **當機保護** — 若 Dolby Atmos 設定應用程式連續啟動失敗，模組會自動暫停 Hook。Speaker Sound Tools 會透過支援 Direct Boot 的 `GuardStatusProvider` 取得設定應用程式端的保護狀態，並在暫停期間顯示警告訊息。
- **恢復 Hook** — 在 Speaker Sound Tools 中點選「**重設當機保護**」，並在確認對話框中選擇「**重設**」。若 Dolby Atmos 設定應用程式正在執行中，模組會立即嘗試恢復 Hook；若畫面未反映變更，請重新開啟設定畫面。當模組、Dolby Atmos 設定應用程式或作業系統版本任一更新時，封鎖也會自動解除。

## 支援語言

本應用程式支援以下 10 種語言：

- English / 日本語 / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

支援 Android 13 以上的「應用程式語言」系統設定（`locales_config.xml`），可在裝置的系統設定中針對個別應用程式切換顯示語言。

## 支援環境與授權條款

- **實測裝置** — 已於 arrows Alpha M08（Android 16）確認正常運作。詳細實作請參閱[開發文件（日文）](implementation.md)。
- **正式版建置** — 以 `minSdk 36`、`targetSdk 36`、`compileSdk 37.2` 建置。APK 僅支援 `arm64-v8a` 架構，並僅收錄上述 10 種支援語言資源；透過 R8 縮減程式碼與資源、排除不必要的詮釋資料，且 JNI 函式庫以不壓縮方式存放於 APK 內。
- **介面與授權條款** — 採用 Material 3 設計，於支援的裝置上自動套用 Dynamic Color。從「**開放原始碼授權條款**」可全螢幕檢視各項授權內容，點選「**複製**」即可複製全文。本專案採 [MIT License](../LICENSE) 授權釋出。

## 支持開發

如果這個專案對你有幫助，歡迎透過 [GitHub Sponsors](https://github.com/sponsors/ryuya0124) 支持我的開發工作。

[![支持開發](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
