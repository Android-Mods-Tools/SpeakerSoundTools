# Speaker Sound Tools

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/SpeakerSoundTools/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · Русский · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

[GitHub Releases](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases) · [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager)

Xposed-модуль, который позволяет включать и отключать переключатель **Использовать аудиоэффекты** в стоковых настройках Dolby Atmos при воспроизведении через встроенный динамик на поддерживаемых устройствах arrows. Требуется Android 16 (API 36) или выше и фреймворк с поддержкой libxposed API 102 (например, Vector).

## Использование

1. Скачайте APK со страницы GitHub Releases и установите его. Также модуль можно устанавливать и обновлять через Android Mods Manager.
2. Включите Speaker Sound Tools в Vector и добавьте приложение настроек Dolby Atmos (`com.motorola.dolby.dolbyui`) в область действия модуля. После первоначальной настройки перезапустите приложение настроек Dolby Atmos.
3. В Speaker Sound Tools включите опцию **Разрешить переключатель Dolby для встроенного динамика**. Само переключение Dolby выполняется на стоковом экране настроек Dolby Atmos.

Опция **Сохранять пользовательский профиль** включена по умолчанию. Она не даёт сбросить выбранный пользовательский профиль, когда Dolby Atmos подгружает стандартные параметры для встроенного динамика. Отредактировать профиль можно в стоковом меню **Dolby Atmos → Настройки**.

## Кэш DexKit и защита от сбоев

- **Предварительный прогрев кэша** — после подключения к Vector модуль Speaker Sound Tools в фоне использует DexKit для поиска целевых методов под хуки по каждой функции внутри приложения настроек Dolby Atmos. Результаты сохраняются для каждой пары версий целевого APK и модуля и повторно используются при следующих запусках, чтобы избежать повторного сканирования.
- **Защита от сбоев** — при повторяющихся сбоях запуска настроек Dolby Atmos модуль автоматически приостанавливает хуки. Speaker Sound Tools получает статус защиты от приложения настроек через поддерживающий Direct Boot провайдер `GuardStatusProvider` и показывает предупреждение, пока хуки приостановлены.
- **Возобновление хуков** — нажмите **Сбросить защиту от сбоев** в Speaker Sound Tools и подтвердите действие кнопкой **Сбросить**. Если настройки Dolby Atmos уже запущены, модуль сразу попытается возобновить работу хуков; если изменения не отобразились, откройте экран настроек заново. Блокировка также снимается автоматически после обновления модуля, приложения настроек Dolby Atmos или сборки ОС.

## Поддерживаемые языки

Приложение переведено на 10 языков:

- English / 日本語 / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Поддерживается выбор языка для отдельного приложения в Android 13+ (`locales_config.xml`), поэтому язык интерфейса можно сменить прямо в системных настройках Android.

## Совместимость и лицензия

- **Проверенное устройство** — работа проверена на arrows Alpha M08 (Android 16). Подробности реализации см. в [технической документации (на японском)](implementation.md).
- **Релизная сборка** — собирается с `minSdk 36`, `targetSdk 36` и `compileSdk 37.2`. APK предназначен только для архитектуры `arm64-v8a` и включает ресурсы только для 10 поддерживаемых языков. Код и ресурсы сжимаются с помощью R8, лишние метаданные удалены, а JNI-библиотеки упакованы в APK без сжатия.
- **Интерфейс и лицензии** — приложение выполнено в стиле Material 3 и автоматически применяет Dynamic Color на поддерживаемых устройствах. В разделе **Лицензии с открытым исходным кодом** можно открыть текст каждой лицензии на весь экран и скопировать его кнопкой **Копировать**. Проект распространяется под лицензией [MIT License](../LICENSE).

## Поддержать разработку

Если этот проект вам полезен, вы можете поддержать мою работу через [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Поддержать разработку](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
