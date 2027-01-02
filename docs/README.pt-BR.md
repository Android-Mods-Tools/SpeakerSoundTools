# Speaker Sound Tools

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/SpeakerSoundTools/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · Português (Brasil) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

[GitHub Releases](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases) · [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager)

Um módulo Xposed que permite ativar ou desativar a opção **Usar efeitos de áudio** nas configurações originais do Dolby Atmos mesmo ao usar o alto-falante integrado em dispositivos arrows compatíveis. Requer Android 16 (API 36) ou superior e um framework compatível com libxposed API 102, como o Vector.

## Como usar

1. Baixe o APK no GitHub Releases e instale-o. Você também pode instalar e atualizar o módulo pelo Android Mods Manager.
2. Ative o Speaker Sound Tools no Vector e adicione o aplicativo de configurações do Dolby Atmos (`com.motorola.dolby.dolbyui`) ao escopo. Na primeira configuração, reabra o aplicativo de configurações do Dolby Atmos.
3. No Speaker Sound Tools, ative **Permitir alternar Dolby no alto-falante integrado**. Para ligar ou desligar o Dolby, use a tela original de configurações do Dolby Atmos.

**Manter perfil Personalizado** vem ativado por padrão. Ele preserva o perfil Personalizado selecionado quando o Dolby Atmos carrega as configurações padrão para o alto-falante integrado. Você pode editar o perfil na tela original **Dolby Atmos → Configurações**.

## Cache do DexKit e proteção contra falhas

- **Aquecimento do cache** — Ao se conectar ao Vector, o Speaker Sound Tools usa o DexKit em segundo plano para localizar os alvos de hook de cada recurso no aplicativo de configurações do Dolby Atmos. Os resultados são salvos para cada combinação de versão do APK alvo e do módulo, sendo reutilizados nas inicializações seguintes para evitar novas varreduras.
- **Proteção contra falhas** — O módulo pausa os hooks automaticamente se o aplicativo de configurações do Dolby Atmos falhar repetidamente ao iniciar. O Speaker Sound Tools recebe o estado da proteção pelo `GuardStatusProvider` (compatível com Direct Boot) e exibe um aviso enquanto os hooks estiverem pausados.
- **Retomar hooks** — No Speaker Sound Tools, toque em **Redefinir proteção contra falhas** e selecione **Redefinir** para confirmar. Se as configurações do Dolby Atmos estiverem em execução, o módulo tenta retomar os hooks imediatamente. Caso a tela não atualize, reabra o aplicativo de configurações. Atualizar o módulo, o aplicativo de configurações do Dolby Atmos ou a compilação do sistema também remove o bloqueio automaticamente.

## Idiomas suportados

O aplicativo oferece suporte a 10 idiomas:

- English / 日本語 / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Há suporte às configurações de idioma por aplicativo do Android 13+ (`locales_config.xml`), permitindo escolher o idioma de exibição individualmente nas Configurações do Android.

## Compatibilidade e licença

- **Dispositivo testado** — Verificado no arrows Alpha M08 com Android 16. Consulte as [notas de implementação (em japonês)](implementation.md) para mais detalhes.
- **Build de lançamento** — Compilado com `minSdk 36`, `targetSdk 36` e `compileSdk 37.2`. O APK é exclusivo para `arm64-v8a` e inclui apenas os recursos dos 10 idiomas suportados. Utiliza R8 para redução de código e recursos, remove metadados desnecessários e armazena as bibliotecas JNI sem compressão no APK.
- **Interface e licenças** — O aplicativo utiliza Material 3 e aplica Dynamic Color automaticamente em dispositivos compatíveis. Toque em **Licenças de código aberto** para visualizar cada licença em tela cheia e em **Copiar** para copiar o texto. Este projeto é licenciado sob a [MIT License](../LICENSE).

## Apoie o desenvolvimento

Se este projeto é útil para você, considere apoiar meu trabalho pelo [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoie o desenvolvimento](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
