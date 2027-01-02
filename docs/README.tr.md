# Speaker Sound Tools

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/SpeakerSoundTools/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · Türkçe · [Español](README.es.md)

[GitHub Releases](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases) · [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager)

Desteklenen arrows cihazlarda dahili hoparlör kullanılırken bile standart Dolby Atmos ayarlarında **Ses efektlerini kullan** seçeneğini açıp kapatmanızı sağlayan bir Xposed modülüdür. Android 16 (API 36) veya üzeri ile Vector gibi libxposed API 102 uyumlu bir framework gerektirir.

## Kullanım

1. GitHub Releases sayfasından APK dosyasını indirip yükleyin. Modülü Android Mods Manager üzerinden de yükleyebilir ve güncelleyebilirsiniz.
2. Vector içinde Speaker Sound Tools modülünü etkinleştirin ve Dolby Atmos ayarları uygulamasını (`com.motorola.dolby.dolbyui`) kapsamına ekleyin. İlk kurulumda Dolby Atmos ayarları uygulamasını kapatıp yeniden açın.
3. Speaker Sound Tools içinde **Dahili hoparlörde Dolby anahtarına izin ver** seçeneğini açın. Dolby’yi açma ve kapatma işlemini standart Dolby Atmos ayarları ekranından yapabilirsiniz.

**Özel profili koru** varsayılan olarak açıktır. Dolby Atmos, dahili hoparlör için varsayılan ayarları yüklerken seçtiğiniz Özel profili korur. Profili standart **Dolby Atmos → Ayarlar** ekranından düzenleyebilirsiniz.

## DexKit önbelleği ve çökme koruması

- **Önbellek ön hazırlığı** — Speaker Sound Tools, Vector’a bağlandığında arka planda DexKit kullanarak Dolby Atmos ayarları uygulamasındaki her özellik için kanca hedeflerini belirler. Sonuçlar hedef APK ve modül sürümü eşleşmesine göre kaydedilir; sonraki başlatmalarda tekrar taramayı önlemek için önbellek yeniden kullanılır.
- **Çökme koruması** — Dolby Atmos ayarları uygulaması art arda başlatılamazsa modül kancaları otomatik olarak duraklatır. Speaker Sound Tools, Direct Boot uyumlu `GuardStatusProvider` aracılığıyla ayarlar uygulamasından koruma durumunu alır ve kancalar duraklatıldığında uyarı gösterir.
- **Kancaları sürdürme** — Speaker Sound Tools içinde **Çökme korumasını sıfırla** öğesine dokunun ve onay penceresinde **Sıfırla** seçeneğini seçin. Dolby Atmos ayarları açıksa modül kancaları hemen sürdürmeyi dener; ekrana yansımazsa ayarlar uygulamasını yeniden açın. Modül, Dolby Atmos ayarları uygulaması veya işletim sistemi derlemesi güncellendiğinde de engel otomatik olarak kaldırılır.

## Desteklenen diller

Uygulama 10 dili destekler:

- English / 日本語 / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Android 13 ve üzeri uygulama bazlı dil ayarlarını (`locales_config.xml`) destekler; böylece cihazın sistem ayarlarından yalnızca bu uygulama için görüntüleme dilini değiştirebilirsiniz.

## Uyumluluk ve lisans

- **Test edilen cihaz** — Android 16 çalıştıran arrows Alpha M08 üzerinde doğrulanmıştır. Ayrıntılar için [uygulama notlarına (Japonca)](implementation.md) bakabilirsiniz.
- **Sürüm derlemesi** — `minSdk 36`, `targetSdk 36` ve `compileSdk 37.2` ile derlenir. APK yalnızca `arm64-v8a` mimarisini hedefler ve yalnızca desteklenen 10 dilin kaynaklarını içerir. Kod ve kaynakları küçültmek için R8 kullanılır, gereksiz meta veriler hariç tutulur ve JNI kütüphaneleri APK içinde sıkıştırılmadan saklanır.
- **Arayüz ve lisanslar** — Uygulama Material 3 tasarımını kullanır ve desteklenen cihazlarda Dynamic Color özelliğini otomatik olarak uygular. Her lisansı tam ekranda görüntülemek için **Açık kaynak lisansları** bölümüne dokunabilir, metni kopyalamak için **Kopyala** düğmesini kullanabilirsiniz. Bu proje [MIT License](../LICENSE) ile lisanslanmıştır.

## Geliştirmeye destek olun

Bu projeyi yararlı bulduysanız çalışmalarıma [GitHub Sponsors](https://github.com/sponsors/ryuya0124) üzerinden destek olabilirsiniz.

[![Geliştirmeye destek olun](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
