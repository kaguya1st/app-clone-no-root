# App Clone No Root — App Cloner By Kaguya

Clone aplikasi Android apa saja **tanpa root**, langsung dari HP. Versi terbaru: **v1.5** (terkonfirmasi jalan di HP pembuatnya, termasuk clone aplikasi split APK seperti Musse & Quetta Browser ).

## Fitur

- Clone aplikasi terpasang jadi aplikasi kedua (ketiga, keempat, tanpa batas) dengan nama dan nama paket custom.
- **Split APK / App Bundle ikut semua**: base + semua split (termasuk `split_config` berisi native `.so`) di-clone dan di-install dalam satu sesi PackageInstaller.
- Rename menyeluruh: package di manifest + `resources.arsc`, provider authorities, permission definisi sendiri, process/taskAffinity, meta-data.
- Native library `.so` dipaksa STORED + page-aligned 16384 dan `extractNativeLibs=true` — fix error `INSTALL_FAILED_INVALID_APK: Failed to extract native libraries, res=-2` pada aplikasi Chromium-based.
- `META-INF/services/*` (ServiceLoader) dipertahankan, hanya file signature lama yang dibuang.
- Signing clone v1 + v2 + v3 dengan kunci yang dibuat di perangkat (Android Keystore).
- **Mode Kompatibilitas** per aplikasi: targetSdk diturunkan maks 28 + legacy external storage, sebagai fallback kalau clone mode standar FC/gagal install.
- Tema terminal hijau matrix, daftar aplikasi lazy-load.

## Cara pakai

1. Install `App-Cloner-By-Kaguya-v1.5.apk`.
2. Buka aplikasi, cari aplikasi yang mau di-clone.
3. Atur nama clone dan suffix paket (kosong = otomatis 2, 3, 4, ...), jumlah clone sekaligus bebas.
4. Ketuk **CLONE SEKARANG**, lalu konfirmasi install di system installer.
5. Kalau clone FC/gagal install, ulangi dengan **Mode Kompatibilitas** dicentang.

## Batasan jujur

Tidak ada jaminan 100% semua aplikasi jalan setelah di-clone tanpa root:

- Aplikasi yang cek **Play Integrity / signature ke server** (sebagian aplikasi bank dan game besar) bisa menolak clone — ini dikunci dari server mereka dan tidak bisa ditembus tanpa root.
- Package name yang di-hardcode di dex dan Google Sign-In/GMS pada clone repack bisa gagal.
- Clone tidak bisa update lewat Play Store; tiap install butuh konfirmasi system installer.

## Build dari source

`build-manual.sh` membangun APK dengan Android SDK build-tools (aapt2, d8, apksigner) tanpa Gradle. Keystore signing dibuat lokal oleh script dan **tidak** disertakan di repo ini.

## Lisensi

MIT — lihat [LICENSE](LICENSE).

## Bahrul1st

- Website: https://bahrul1st.pages.dev
- Mirror: https://kaguya1st.github.io/kaguya1st/
- YouTube: https://www.youtube.com/@BahrulChannel
- TikTok: https://www.tiktok.com/@arul1st
- Instagram: https://www.instagram.com/bahrul1st
- Facebook: https://www.facebook.com/kaguya1996
- GitHub: https://github.com/kaguya1st
