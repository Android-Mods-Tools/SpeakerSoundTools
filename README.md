# Speaker Sound Tools

日本語 · [English](README.en.md)

[GitHub Releases](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases)

arrowsの内蔵スピーカーを使っている間も、純正Dolby Atmos画面の「オーディオ効果を使用する」をオン・オフできるXposedモジュールです。Android 16（API 36）以降と、libxposed API 102対応のVector等の環境が必要です。

## 使い方

1. APKをインストールします。
2. VectorでSpeaker Sound Toolsを有効にし、Dolby Atmosの設定アプリ（`com.motorola.dolby.dolbyui`）をスコープに追加します。初回はDolby Atmosの設定アプリを開き直します。
3. Speaker Sound Toolsで「本体スピーカーでDolbyの切り替えを許可」をオンにします。Dolbyのオン・オフは純正の画面で切り替えます。

「カスタムプロファイルを保持」は初期状態でオンです。Dolby Atmosが内蔵スピーカー用の初期プロファイルを読み込む際、選択中のカスタムプロファイルを保持します。プロファイルの編集は純正の「Dolby Atmos → 設定」で行えます。

## 対象解決のキャッシュとクラッシュ保護

- **機能別キャッシュ**: Dolby Atmos設定アプリ内のフック先は機能別に動的に解決し、対象APKとモジュールのバージョンごとに永続キャッシュします。変更がない起動では再解析を行いません。
- **クラッシュ保護**: 起動時の連続失敗を検知するとDolby Atmosフックを自動停止します。停止中はアプリ画面にブロック状態が表示され、「クラッシュ保護を解除」から手動で解除できます（Dolby Atmos設定アプリを開き直すと反映）。モジュール・対象アプリ・OSビルドの更新時にも自動解除されます。

## 対応環境・ライセンス

動作確認の対象はarrows Alpha M08のAndroid 16です。詳細は[開発資料](docs/implementation.md)を参照してください。本プロジェクトは[MIT License](LICENSE)です。
