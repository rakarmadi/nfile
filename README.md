# nFile

File manager Android untuk Galaxy S26 (arm64, sideload). Kotlin + Compose + Material 3, `minSdk 30`, `targetSdk 36`.

## Build

```sh
./gradlew :app:assembleRelease   # app/build/outputs/apk/release/app-release.apk
./gradlew :app:testDebugUnitTest
```

Build pertama menjalankan `native/build-7zz.sh` (lewat task `build7zz`): 7-Zip 26.04 dikompilasi dengan NDK jadi `app/src/main/jniLibs/<abi>/lib7zz.so` (16 KB page-aligned). Release hanya `arm64-v8a`; debug ikut `x86_64` untuk emulator.

Release signing membaca `local.properties` (gitignored):

```properties
nfile.keystore=nfile-release.jks
nfile.keystore.password=...
nfile.key.alias=nfile
nfile.key.password=...
```

Backup `nfile-release.jks` dan `local.properties`. Kalau key hilang, user harus uninstall dulu sebelum bisa update.

## Baseline Profile

```sh
ANDROID_SERIAL=<device> ./gradlew :app:generateReleaseBaselineProfile
# di emulator x86_64:
ANDROID_SERIAL=emulator-5554 ./gradlew -Pnfile.emulator :app:generateReleaseBaselineProfile
```

Hasilnya masuk `app/src/release/generated/baselineProfiles/` dan ikut ter-commit. Jalankan ulang setelah perubahan besar di UI. Uninstall dulu nFile yang ditandatangani key lain di device itu.

## Struktur

- `fs/` — listing lokal, volume, kategori + pencarian nama via MediaStore, arsip lewat 7zz (`SevenZip`, `Archive`), pencarian isi, analisis penyimpanan, Sampah per volume
- `priv/` — Shizuku (user service sebagai shell) dan root (`su`) untuk Android/data, Android/obb, dan `/`
- `net/` — `RemoteFs` (SMB/smbj, SFTP/JSch, FTP+FTPS/commons-net, WebDAV/OkHttp, plus `LocalStore`), koneksi tersimpan (password dienkripsi Android Keystore), FTP server (Apache FtpServer)
- `ops/` — antrean operasi (salin/pindah/hapus/impor/ekstrak/kompres), foreground service
- `ui/` — layar HP (bottom nav 4 tab) dan layar lebar ≥ 840dp (sidebar + dual pane, DeX); viewer gambar/teks/PDF; pencarian; analisis
- `mockup/index.html` — mockup desain semua tahap

## Shortcut keyboard (DeX)

| Tombol | Aksi |
|---|---|
| Tab / Ctrl+Tab | ganti panel / ganti tab |
| Ctrl+T / Ctrl+W | tab baru / tutup tab |
| Ctrl+L / Ctrl+F | ketik path / cari |
| F2 / F5 / F6 / F7 | ganti nama / salin ke panel lain / pindah ke panel lain / baru |
| Del / Shift+Del | ke Sampah / hapus permanen |
| Ctrl+A / C / X / V | pilih semua / salin / potong / tempel |
| Backspace / Alt+↑ / Alt+← | naik folder / naik folder / kembali |
| Enter / Alt+Enter / Space | buka / properti / tandai |

Pencarian nama memakai MediaStore: di Android 11+ semua tulisan ke `/storage` lewat FUSE, jadi index-nya selalu terbaru tanpa index sendiri.

## Arsip

Dibuka seperti folder: 7z, ZIP (termasuk AES), RAR/RAR5, tar, gz, bz2, xz, zstd, iso, cab, dan APK/JAR (lihat isi). `.tar.gz`/`.tar.zst` tampil sebagai satu file `.tar` di dalamnya; buka lagi untuk isinya. Kompres ke ZIP atau 7z, opsional password AES-256. Password arsip hanya disimpan di memori selama app berjalan.

## Android/data, Android/obb, root

- **Shizuku**: install Shizuku, jalankan (wireless debugging atau adb), lalu Alat → Shizuku → izinkan.
- **Root**: Alat → Root. Aktif hanya kalau `su` benar-benar memberi uid 0.

Di folder ini tidak ada Sampah: hapus selalu permanen dan selalu minta konfirmasi. Konflik nama saat salin otomatis jadi `nama (1)`.

## Jaringan

Jaringan → Tambah: SMB (wajib nama share), SFTP, FTP, FTPS, WebDAV. Tombol **Tes** mencoba login + listing tanpa menyimpan. Server tampil di sidebar layar lebar; F5/F6 bekerja antar HP ↔ server ↔ server.

- Salin/pindah lintas tujuan lewat antrean operasi yang sama (dialog konflik, jeda, batal). Pindah menghapus sumber hanya setelah file sampai.
- Hapus di server selalu permanen dan minta konfirmasi.
- Buka file dari server = unduh ke cache dulu, lalu dibuka.
- SFTP: kunci host disimpan saat koneksi pertama (`files/known_hosts`); kalau berubah, koneksi ditolak. Login password saja.
- Deteksi otomatis: SMB/SFTP yang mengumumkan diri lewat mDNS (Samba, NAS, macOS). PC Windows ditambah manual lewat IP.
- **FTP server**: Jaringan → Bagikan HP ke PC. `ftp://<IP-HP>:2121`, user `nfile`, password acak per instalasi, port pasif 2122–2130. Tidak terenkripsi; matikan setelah dipakai.

## Lisensi pihak ketiga

`app/src/main/assets/licenses.txt` berisi daftar komponen, semua NOTICE Apache, dan teks lisensi lengkap (Apache 2.0, MIT, BSD/ISC, Bouncy Castle, 7-Zip + LGPL 2.1). Ditampilkan di Alat → Lisensi open source. File `META-INF/LICENSE*`/`NOTICE*` dari jar dibuang saat packaging karena path-nya bentrok; isinya sudah ada di file itu. **Perbarui file ini setiap kali menambah atau menaikkan versi dependency.**

## Rilis

1. Naikkan `versionCode` dan `versionName` di `app/build.gradle.kts`, tambah entri di `CHANGELOG.md`.
2. `./gradlew :app:testDebugUnitTest :app:assembleRelease`
3. Unggah `app-release.apk` sebagai `nfile-<versi>.apk` ke GitHub Releases, isi catatan dari `CHANGELOG.md`.

## Lisensi

Kode nFile: MIT (`LICENSE`). Komponen pihak ketiga punya lisensinya sendiri, lihat `app/src/main/assets/licenses.txt`.
