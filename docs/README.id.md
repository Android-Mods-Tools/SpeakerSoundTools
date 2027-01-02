# Speaker Sound Tools

[![GitHub stars](https://img.shields.io/github/stars/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=e0a500)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/Android-Mods-Tools/SpeakerSoundTools/total?style=flat-square&color=007ec6)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases)
[![GitHub release](https://img.shields.io/github/v/release/Android-Mods-Tools/SpeakerSoundTools?style=flat-square&color=2da44e)](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases/latest)
![Android 16+](https://img.shields.io/badge/Android-16%2B-168454?style=flat-square&logo=android&logoColor=white)

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · Bahasa Indonesia · [Türkçe](README.tr.md) · [Español](README.es.md)

[GitHub Releases](https://github.com/Android-Mods-Tools/SpeakerSoundTools/releases) · [Android Mods Manager](https://github.com/Android-Mods-Tools/AndroidModsManager)

Modul Xposed yang memungkinkan Anda mengaktifkan atau menonaktifkan **Gunakan efek audio** pada setelan bawaan Dolby Atmos saat menggunakan speaker bawaan di perangkat arrows yang didukung. Memerlukan Android 16 (API 36) atau lebih baru serta framework libxposed API 102 seperti Vector.

## Cara penggunaan

1. Unduh APK dari GitHub Releases lalu pasang. Anda juga dapat memasang dan memperbarui modul ini melalui Android Mods Manager.
2. Aktifkan Speaker Sound Tools di Vector dan tambahkan aplikasi setelan Dolby Atmos (`com.motorola.dolby.dolbyui`) ke dalam cakupannya. Pada pengaturan pertama kali, buka kembali aplikasi setelan Dolby Atmos.
3. Di Speaker Sound Tools, aktifkan **Izinkan tombol Dolby pada speaker bawaan**. Pengaktifan dan penonaktifan Dolby tetap dilakukan melalui layar setelan bawaan Dolby Atmos.

**Pertahankan profil Kustom** aktif secara default. Fitur ini mempertahankan profil Kustom yang Anda pilih ketika Dolby Atmos memuat setelan default untuk speaker bawaan. Anda dapat mengedit profil di layar bawaan **Dolby Atmos → Setelan**.

## Cache DexKit dan perlindungan crash

- **Pembuatan awal cache** — Saat Speaker Sound Tools terhubung ke Vector, modul menggunakan DexKit di latar belakang untuk mengidentifikasi target hook setiap fitur di dalam aplikasi setelan Dolby Atmos. Hasilnya disimpan untuk setiap kombinasi versi APK target dan modul, lalu digunakan kembali pada peluncuran berikutnya untuk mengurangi pemindaian ulang.
- **Perlindungan crash** — Modul akan menjeda hook secara otomatis jika aplikasi setelan Dolby Atmos berulang kali gagal dijalankan. Speaker Sound Tools menerima status perlindungan dari aplikasi setelan melalui `GuardStatusProvider` yang mendukung Direct Boot dan menampilkan peringatan selama hook dijeda.
- **Melanjutkan hook** — Di Speaker Sound Tools, ketuk **Reset perlindungan crash**, lalu pilih **Reset** untuk mengonfirmasi. Jika setelan Dolby Atmos sedang berjalan, modul akan segera mencoba melanjutkan hook. Buka kembali layar setelan jika perubahan belum terlihat. Pembaruan modul, aplikasi setelan Dolby Atmos, atau build OS juga akan menghapus blokir secara otomatis.

## Bahasa yang didukung

Aplikasi ini mendukung 10 bahasa:

- English / 日本語 / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Mendukung pengaturan bahasa per aplikasi pada Android 13+ (`locales_config.xml`), sehingga Anda dapat memilih bahasa tampilan khusus untuk aplikasi ini melalui Setelan Android.

## Kompatibilitas dan lisensi

- **Perangkat yang diuji** — Diverifikasi pada arrows Alpha M08 dengan Android 16. Lihat [catatan implementasi (Bahasa Jepang)](implementation.md) untuk detail lebih lanjut.
- **Build rilis** — Dibangun dengan `minSdk 36`, `targetSdk 36`, dan `compileSdk 37.2`. APK hanya menargetkan arsitektur `arm64-v8a` dan hanya menyertakan resource untuk 10 bahasa yang didukung. Menggunakan R8 untuk memperkecil kode dan resource, menghapus metadata yang tidak diperlukan, serta menyimpan pustaka JNI tanpa kompresi di dalam APK.
- **Antarmuka dan lisensi** — Aplikasi ini menggunakan Material 3 dan menerapkan Dynamic Color secara otomatis pada perangkat yang mendukung. Ketuk **Lisensi sumber terbuka** untuk membaca setiap lisensi dalam layar penuh, lalu ketuk **Salin** untuk menyalin teksnya. Proyek ini dirilis di bawah [MIT License](../LICENSE).

## Dukung pengembangan

Jika proyek ini bermanfaat bagi Anda, Anda bisa mendukung pengembangannya melalui [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Dukung pengembangan](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
