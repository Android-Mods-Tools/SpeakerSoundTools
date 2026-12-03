# 実装と検証

- 解析対象はFCNT arrows Alpha M08の保存済み純正ROM。ビルドは `W1VH36H.80-34-2-2-1-12-4`、Android 16、2026-11-01。元のイメージを読み取り専用で開き、別の場所に対象ファイルだけを抽出した。
- `system_ext_b:/priv-app/daxService/daxService.apk`（DAX 06.04.00）の `DolbyAudioEffect.setDsOn` は、Dolbyの論理状態を音響パラメーターに書いてから、Android AudioEffectの有効状態を変更する。アプリはセッション0のDolby DAPだけ、後者にスピーカーの条件を適用する。
- ルートはAndroidのメディア用出力先で判定する。複数の出力がある場合は、全部が本体スピーカーの場合に限って適用する。出力変更、Dolbyのエフェクト再作成、Vectorの設定変更で状態を更新する。
- Spatializerの対応機器リストを取得できる場合は本体スピーカーだけを対象にする。Dolbyのメディア向け設定や他の出力先の設定は書き換えない。ゲーム専用の低遅延DAPエンジンはこの実装の検証対象外。
- Dolbyの既存サービスで処理する。設定アプリの常駐サービスや周期監視は不要。

## ビルド

JDK 21、Android SDK 37.2、Build Tools 37.0.0で `./gradlew :app:assembleRelease :app:lintRelease` を実行する。専用鍵とパスワードを `.signing/` に復元し、`tools/sign-release.sh` で配布APKを作る。

参考資料：[Android AudioEffect](https://developer.android.com/reference/android/media/audiofx/AudioEffect#setEnabled(boolean))、[FCNTのDolby FAQ](https://www.fcnt.com/faq/13868/)。
