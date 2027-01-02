# Speaker Sound Tools

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/SpeakerSoundTools/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · Español

[GitHub Releases](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases) · [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager)

Un módulo Xposed que te permite activar o desactivar **Usar efectos de audio** en los ajustes originales de Dolby Atmos mientras utilizas el altavoz integrado en dispositivos arrows compatibles. Requiere Android 16 (API 36) o posterior y un framework compatible con libxposed API 102, como Vector.

## Uso

1. Descarga el APK desde GitHub Releases e instálalo. También puedes instalar y actualizar el módulo mediante Android Mods Manager.
2. Activa Speaker Sound Tools en Vector y añade la aplicación de ajustes de Dolby Atmos (`com.motorola.dolby.dolbyui`) a su ámbito. Tras la configuración inicial, vuelve a abrir la aplicación de ajustes de Dolby Atmos.
3. En Speaker Sound Tools, activa **Permitir activar o desactivar Dolby en el altavoz integrado**. Para encender o apagar Dolby, usa la pantalla original de ajustes de Dolby Atmos.

**Mantener perfil Personalizado** viene activado de forma predeterminada. Conserva el perfil Personalizado elegido cuando Dolby Atmos carga los ajustes predeterminados del altavoz integrado. Puedes editar el perfil desde la pantalla original **Dolby Atmos → Ajustes**.

## Caché de DexKit y protección contra fallos

- **Precarga de caché** — Cuando Speaker Sound Tools se conecta a Vector, utiliza DexKit en segundo plano para localizar los objetivos de hook de cada función dentro de la aplicación de ajustes de Dolby Atmos. Los resultados se guardan por cada combinación de versión del APK objetivo y del módulo, y se reutilizan en los inicios posteriores para evitar análisis repetidos.
- **Protección contra fallos** — El módulo pausa sus hooks automáticamente si la aplicación de ajustes de Dolby Atmos falla al iniciarse de forma repetida. Speaker Sound Tools recibe el estado de protección desde la aplicación de ajustes a través de `GuardStatusProvider` (compatible con Direct Boot) y muestra una advertencia mientras los hooks permanecen pausados.
- **Reanudar los hooks** — En Speaker Sound Tools, toca **Restablecer protección contra fallos** y selecciona **Restablecer** para confirmar. Si los ajustes de Dolby Atmos están abiertos, el módulo intentará reanudar los hooks de inmediato. Si no ves el cambio reflejado, vuelve a abrir la pantalla de ajustes. El bloqueo también se elimina automáticamente cuando se actualiza el módulo, la aplicación de ajustes de Dolby Atmos o la compilación del sistema operativo.

## Idiomas compatibles

La aplicación es compatible con 10 idiomas:

- English / 日本語 / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Admite la configuración de idioma por aplicación de Android 13 y versiones posteriores (`locales_config.xml`), lo que te permite elegir el idioma de visualización de forma individual desde los Ajustes de Android.

## Compatibilidad y licencia

- **Dispositivo probado** — Verificado en arrows Alpha M08 con Android 16. Consulta las [notas de implementación (en japonés)](implementation.md) para más detalles.
- **Compilación de lanzamiento** — Compilada con `minSdk 36`, `targetSdk 36` y `compileSdk 37.2`. El APK está dirigido exclusivamente a `arm64-v8a` e incluye solo los recursos de los 10 idiomas compatibles. Usa R8 para reducir el código y los recursos, excluye metadatos innecesarios y almacena las bibliotecas JNI sin comprimir dentro del APK.
- **Interfaz y licencias** — La aplicación usa Material 3 y aplica Dynamic Color automáticamente en dispositivos compatibles. Toca **Licencias de código abierto** para ver cada licencia a pantalla completa y **Copiar** para copiar su texto. Este proyecto se distribuye bajo la [MIT License](../LICENSE).

## Apoya el desarrollo

Si este proyecto te resulta útil, puedes apoyar mi trabajo a través de [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoya el desarrollo](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
