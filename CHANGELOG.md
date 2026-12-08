# Changelog

## Unreleased

- **Networking**: S3-compatible storage (AWS S3, MinIO, Cloudflare R2). Endpoint in host, access key in user, secret key in password, `bucket[/prefix]` in root; path-style requests, HTTPS toggle.

## 0.1.1-beta — 2026-10-13

- English app UI. The whole interface (Home, Files, Network, Tools, dialogs, notifications) is now in English.
- Bug-fix release otherwise; no behavior changes. Same feature set as 0.1.0-beta.

## 0.1.0-beta — 2026-10-13

First beta release. Sideload distribution, arm64 only, optimized for Galaxy S26. Requires Android 11+.

### Included

- **Files**: browse, copy, move, rename, and delete through a background operation queue with pause, cancel, and conflict dialogs; selection mode, tabs, bookmarks, and hidden files.
- **Trash**: per-volume trash with undo and automatic cleanup after 30 days.
- **Wide screens and DeX**: sidebar, dual panes, context menus, drag-and-drop, and Total Commander-style shortcuts (F2/F5/F6/F7, Ctrl+C/X/V, Tab).
- **Built-in viewers**: images with pan and zoom, text/code with large-file support and syntax highlighting (editing up to 1 MB), and PDF.
- **Search**: filenames through MediaStore and text file contents.
- **Storage analysis**: largest folders, large files, duplicates, and old downloads.
- **Archives** (7-Zip 26.04): browse and extract 7z, ZIP (including AES), RAR/RAR5, tar, gz, bz2, xz, zstd, and iso; create ZIP/7z archives with optional passwords.
- **System access**: Android/data and Android/obb through Shizuku; system-wide access through root.
- **Networking**: SMB, SFTP, FTP, FTPS, and WebDAV; transfers between the phone and servers, including server-to-server transfers; SMB/SFTP discovery through mDNS.
- **FTP server**: share internal storage with a PC on the same Wi-Fi network.

### Not yet supported

- Cloud storage (Google Drive, OneDrive, Dropbox): planned for the next stage.
- Video streaming from servers: files are downloaded before opening.
- SFTP private-key login.

### Not yet tested on physical devices

Root, FTPS, WebDAV over HTTPS, mDNS discovery, and DeX context menus and drag-and-drop. Please report issues if these features do not work.

### Installation

Download the APK, allow installation from this source, then grant "All files access" on first launch. Updates signed with the same key can be installed over this version. GitHub Releases can be tracked through Obtainium.
