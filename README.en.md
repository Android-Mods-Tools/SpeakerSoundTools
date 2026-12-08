# Speaker Sound Tools

[日本語](README.md) · English

[GitHub Releases](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases)

An Xposed module that lets you toggle **Use audio effects** in the stock Dolby Atmos settings while using the built-in speaker on supported arrows devices. Requires Android 16 (API 36) or later and a libxposed API 102 framework such as Vector.

## Usage

1. Install the APK.
2. Enable Speaker Sound Tools in Vector and add the Dolby Atmos settings app (`com.motorola.dolby.dolbyui`) to its scope. On first setup, reopen the Dolby Atmos settings app.
3. Turn on **Allow Dolby toggle on built-in speaker** in Speaker Sound Tools. Toggle Dolby on or off from the stock Dolby Atmos screen.

**Keep Custom profile** is enabled by default. It keeps your selected Custom profile when Dolby Atmos loads default settings for the built-in speaker. You can edit the profile in the stock **Dolby Atmos → Settings** screen.

## Cached discovery and crash protection

- **Per-feature cache**: Hook targets inside the Dolby Atmos settings app are resolved dynamically per feature and cached persistently per target APK and module version, avoiding repeated scans when unchanged.
- **Crash protection**: Repeated startup failures automatically pause the Dolby Atmos hooks. While paused, the app displays a blocked status notice and lets you clear the block with **Reset crash protection** (reopen the Dolby Atmos settings app to apply). Blocks also reset automatically when the module, target app, or OS build is updated.

## Compatibility and license

Verified on arrows Alpha M08 running Android 16. See [implementation notes (Japanese)](docs/implementation.md) for details. Licensed under the [MIT License](LICENSE).
