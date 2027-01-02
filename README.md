# Speaker Sound Tools

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/SpeakerSoundTools/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)

日本語 · [English](README.en.md) · [한국어](docs/README.ko.md) · [简体中文](docs/README.zh-CN.md) · [繁體中文](docs/README.zh-TW.md) · [Русский](docs/README.ru.md) · [Português (Brasil)](docs/README.pt-BR.md) · [Bahasa Indonesia](docs/README.id.md) · [Türkçe](docs/README.tr.md) · [Español](docs/README.es.md)

[GitHub Releases](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases) · [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager)

対応する arrows 端末の内蔵スピーカーを使っている間も、純正の Dolby Atmos 設定画面で「オーディオ効果を使用する」をオン・オフできる Xposed モジュールです。Android 16（API 36）以降と、Vector などの libxposed API 102 対応環境が必要です。

## 使い方

1. GitHub Releases から APK をダウンロードしてインストールします。Android Mods Manager からもインストール・更新できます。
2. Vector で Speaker Sound Tools を有効にし、Dolby Atmos 設定アプリ（`com.motorola.dolby.dolbyui`）をスコープに追加します。初回は Dolby Atmos 設定アプリを開き直します。
3. Speaker Sound Tools で「本体スピーカーでDolbyの切り替えを許可」をオンにします。Dolby のオン・オフは純正の Dolby Atmos 設定画面で切り替えます。

「カスタムプロファイルを保持」は初期状態でオンです。Dolby Atmos が内蔵スピーカー用の初期プロファイルを読み込む際、選択中のカスタムプロファイルを保持します。プロファイルの編集は純正の「Dolby Atmos → 設定」で行えます。

## DexKit キャッシュとクラッシュ保護

- **キャッシュの事前生成**　Vector に接続すると、Speaker Sound Tools はバックグラウンドで DexKit を使い、Dolby Atmos 設定アプリ内のフック先を機能ごとに特定します。結果は対象 APK とモジュールのバージョンの組み合わせごとに保存し、次回以降はキャッシュを再利用して再解析を抑えます。
- **クラッシュ保護**　Dolby Atmos 設定アプリの起動に繰り返し失敗すると、モジュールはフックを自動停止します。Speaker Sound Tools は Direct Boot 対応の `GuardStatusProvider` を通じて設定アプリ側の保護状態を受け取り、停止中は警告を表示します。
- **フックの再開**　Speaker Sound Tools で「クラッシュ保護を解除」をタップし、確認画面で「解除」を選びます。Dolby Atmos 設定アプリが起動中なら、そのままフックの再開を試みます。画面に反映されない場合は設定画面を開き直してください。モジュール、Dolby Atmos 設定アプリ、OS ビルドのいずれかが更新された場合も、ブロックは自動で解除されます。

## 対応言語

次の 10 言語に対応しています。

- English / 日本語 / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Android 13 以降の OS「アプリの言語」設定（`locales_config.xml`）に対応しており、端末のシステム設定からアプリ単位で表示言語を変更できます。

## 対応環境・ライセンス

- **動作確認環境**　arrows Alpha M08（Android 16）で動作を確認しています。詳細は[開発資料（日本語）](docs/implementation.md)を参照してください。
- **リリースビルド**　`minSdk 36`、`targetSdk 36`、`compileSdk 37.2` でビルドします。APK を `arm64-v8a` 専用とし、収録言語を対応する 10 言語に絞っています。R8 でコードとリソースを縮小し、不要なメタデータを除外します。JNI ライブラリは APK 内に非圧縮で格納します。
- **画面とライセンス**　アプリは Material 3 を採用し、対応端末では Dynamic Color を自動適用します。「オープンソースライセンス」から各ライセンスを全画面で表示し、「コピー」で本文をコピーできます。本プロジェクトは [MIT License](LICENSE) で公開しています。

## 開発を応援する

このプロジェクトが役に立ったら、[GitHub Sponsors](https://github.com/sponsors/ryuya0124) で開発を応援していただけるとうれしいです。

[![開発を応援する](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
