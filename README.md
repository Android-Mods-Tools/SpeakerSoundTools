# Speaker Sound Tools

日本語 · [English](README.en.md)

[GitHub Releases](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases) · [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager)

対応するarrows端末の内蔵スピーカーを使っている間も、純正のDolby Atmos設定画面で「オーディオ効果を使用する」をオン・オフできるXposedモジュールです。Android 16（API 36）以降と、Vectorなどのlibxposed API 102対応環境が必要です。

## 使い方

1. GitHub ReleasesからAPKをダウンロードしてインストールします。Android Mods Managerからもインストール・更新できます。
2. VectorでSpeaker Sound Toolsを有効にし、Dolby Atmos設定アプリ（`com.motorola.dolby.dolbyui`）をスコープに追加します。初回はDolby Atmos設定アプリを開き直します。
3. Speaker Sound Toolsで「本体スピーカーでDolbyの切り替えを許可」をオンにします。Dolbyのオン・オフは純正のDolby Atmos設定画面で切り替えます。

「カスタムプロファイルを保持」は初期状態でオンです。Dolby Atmosが内蔵スピーカー用の初期プロファイルを読み込む際、選択中のカスタムプロファイルを保持します。プロファイルの編集は純正の「Dolby Atmos → 設定」で行えます。

## DexKitキャッシュとクラッシュ保護

- **キャッシュの事前生成**　Vectorに接続すると、Speaker Sound ToolsはバックグラウンドでDexKitを使い、Dolby Atmos設定アプリ内のフック先を機能ごとに特定します。結果は対象APKとモジュールのバージョンの組み合わせごとに保存し、次回以降はキャッシュを再利用して再解析を抑えます。
- **クラッシュ保護**　Dolby Atmos設定アプリの起動に繰り返し失敗すると、モジュールはフックを自動停止します。Speaker Sound ToolsはDirect Boot対応の`GuardStatusProvider`を通じて設定アプリ側の保護状態を受け取り、停止中は警告を表示します。
- **フックの再開**　Speaker Sound Toolsで「クラッシュ保護を解除」をタップし、確認画面で「解除」を選びます。Dolby Atmos設定アプリが起動中なら、そのままフックの再開を試みます。画面に反映されない場合は設定画面を開き直してください。モジュール、Dolby Atmos設定アプリ、OSビルドのいずれかが更新された場合も、ブロックは自動で解除されます。

## 対応環境・ライセンス

- **動作確認環境**　arrows Alpha M08（Android 16）で動作を確認しています。詳細は[開発資料（日本語）](docs/implementation.md)を参照してください。
- **リリースビルド**　`0.1.16`（`minSdk 36`、`targetSdk 36`、`compileSdk 37.2`）では、APKを`arm64-v8a`専用とし、収録言語を日本語と英語に絞っています。R8でコードとリソースを縮小し、不要なメタデータを除外します。JNIライブラリはAPK内に非圧縮で格納します。
- **画面とライセンス**　アプリはMaterial 3を採用し、対応端末ではDynamic Colorを自動適用します。「オープンソースライセンス」から各ライセンスを全画面で表示し、「コピー」で本文をコピーできます。本プロジェクトは[MIT License](LICENSE)で公開しています。
