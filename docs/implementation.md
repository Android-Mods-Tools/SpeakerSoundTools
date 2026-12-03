# 実装と検証

- 対象はFCNT arrows Alpha M08のAndroid 16。純正ビルド `W1VH36H.80-34-2-2-1-12-4` の `MotoDolbyDax3.apk` と `daxService.apk` を読み取り専用で確認した。
- `PreferenceProvider.getDolbyAlwaysOnForLoudspeaker()` はスイッチの表示と有効化警告を制御する。`DsDolbySettings.isDolbyAlwaysActiveFeatureEnabled(Context)` は出力切り替えに伴うDolbyの自動有効化を決める。ユーザーの許可がオンの間、両方の判定を無効にして純正設定からの切り替えを通す。
- 内蔵スピーカーの強制有効化で保存された以前の選択だけを解除する。純正アプリが現在の切り替え結果を管理し、Dolbyサービスが通常の経路で実際の音響処理へ反映する。
- 以前のモジュールからホット更新した場合、Dolbyサービス側で旧フックを外して出力に対する強制オフを終了する。新しいフックは純正の設定アプリで動作する。

## 実機確認

純正Dolby Atmos画面でオン・オフを切り替え、AudioFlingerの出力エフェクト `DAP` も有効・無効に連動することを確認した。メディア音量7/15で同一のテスト信号を内蔵スピーカーからオン・オフ各2回再生し、本体マイクで測定した。オン時の1.86 kHz成分は平均9.1 dB高かった。試験後はDolbyを試験前のオンに戻した。

## ビルド

JDK 21、Android SDK 37.2、Build Tools 37.0.0で `./gradlew :app:assembleRelease :app:lintRelease` を実行する。専用鍵とパスワードを `.signing/` に復元し、`tools/sign-release.sh` で配布APKを作る。
