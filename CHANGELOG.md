# Catatan rilis

## 0.1.0-beta — 2026-10-13

Rilis beta pertama. Sideload, khusus arm64 (dioptimalkan untuk Galaxy S26), Android 11+.

### Ada di versi ini

- **File**: browse, salin/pindah/ganti nama/hapus lewat antrean di background (jeda, batal, dialog konflik), mode pilih, tab, bookmark, file tersembunyi.
- **Sampah**: hapus masuk Sampah per penyimpanan, bisa diurungkan, dibersihkan otomatis setelah 30 hari.
- **Layar lebar & DeX**: sidebar + dua panel, klik kanan, drag-drop, shortcut ala Total Commander (F2/F5/F6/F7, Ctrl+C/X/V, Tab).
- **Viewer bawaan**: gambar (geser, zoom), teks/kode (file besar, syntax highlight, edit ≤ 1 MB), PDF.
- **Pencarian**: nama file (MediaStore, instan) dan isi file teks.
- **Analisis penyimpanan**: folder terbesar, file besar, duplikat, unduhan lama.
- **Arsip** (7-Zip 26.04): buka seperti folder dan ekstrak 7z, ZIP (termasuk AES), RAR/RAR5, tar, gz, bz2, xz, zstd, iso; kompres ke ZIP/7z dengan password opsional.
- **Akses sistem**: Android/data dan Android/obb lewat Shizuku; seluruh sistem lewat root.
- **Jaringan**: SMB, SFTP, FTP, FTPS, WebDAV; salin antar HP dan server, termasuk server ke server; deteksi SMB/SFTP lewat mDNS.
- **FTP server**: bagikan penyimpanan internal ke PC di Wi-Fi yang sama.

### Belum ada

- Cloud (Google Drive, OneDrive, Dropbox): tahap berikutnya.
- Streaming video dari server (file diunduh dulu sebelum dibuka).
- Login SFTP dengan private key.

### Belum diuji di perangkat asli

Root, FTPS, WebDAV lewat HTTPS, deteksi mDNS, klik kanan dan drag-drop di DeX. Laporkan kalau ada yang tidak jalan.

### Instal

Unduh `nfile-0.1.0-beta.apk`, izinkan instal dari sumber tidak dikenal, lalu beri izin "Akses semua file" saat pertama dibuka. Update berikutnya ditandatangani dengan kunci yang sama, jadi bisa dipasang di atas versi ini (cocok untuk Obtainium).
