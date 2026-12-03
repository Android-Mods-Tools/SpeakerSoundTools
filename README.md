# Speaker Sound Tools

arrowsの本体スピーカーでメディアを再生するときだけ、Dolbyの音響処理をオフにできます。初期設定はオフです。

1. APKをインストールします。
2. VectorでSpeaker Sound Toolsを有効にし、スコープに「Dolby Atmosサービス」（`com.dolby.daxservice`）を選択します。初回はVectorがDolbyサービスを読み込み直してから反映されます。
3. アプリで「本体スピーカーではDolbyをオフ」をオンにします。

イヤホン、Bluetooth、USBなどに切り替えると、Dolbyの設定に従う状態に戻ります。利用をやめるときは、Vectorでモジュールを外す前にアプリのスイッチをオフにします。

対象はarrows Alpha M08のAndroid 16。確認内容は[開発資料](docs/implementation.md)にあります。
