# Changelog

## 0.2.1-beta — 2026-12-08

- **Performance**: regenerated Baseline Profile and Startup Profile on Galaxy S26 (Android 17) covering Grid view, Network, and Tools (`20,106` rules, `+1,595` new AOT rules) for faster cold start and smoother scrolling.

## 0.2.0-beta — 2026-12-08

- **S3 multipart upload & copy**: files > 64 MB upload automatically via S3 Multipart Upload (16 MB chunks, abort-on-failure), and S3 renames/copies > 100 MB (including > 5 GB objects) use `UploadPartCopy` multipart copy.
- **SFTP private-key login**: import or paste OpenSSH/PEM private keys (Ed25519/RSA/ECDSA) with optional passphrase, stored AES-GCM encrypted in Android Keystore.
- **Background streaming service**: `StreamService` foreground service keeps the loopback HTTP Range proxy (`StreamProxy`) alive when streaming SMB/SFTP/FTP/WebDAV media to external players in the background, with a Stop notification action and 15-minute idle auto-stop.
- **Grid view, fast scroller, pull-to-refresh & per-folder preferences**: switch between list and adaptive thumbnail grid view, drag the right-edge fast scroller with jump indicator on large folders (40+ items), pull down to refresh, and remember sort order and grid/list layout per folder.
- **Remote item options (`⋮`) & S3 temporary share links**: remote items now support a full options sheet with *Stream with…*, *Download & open*, *Download to Downloads*, S3 presigned link copy (`1h`, `6h`, `24h`), *Rename*, *Copy*, *Move*, *Copy path*, and *Delete permanently*.
- **Batch rename**: rename multiple selected local or remote files at once using *Find & replace*, *Prefix / suffix*, or *Numbering* with live preview, collision/invalid-name checks, and safe two-phase temp renames.
- **Viewer & Analyzer upgrades**: in-file search with match navigation/highlighting and word-wrap toggle in `TextViewer`; high-resolution `BitmapRegionDecoder` tile zoom (up to 16× with EXIF orientation support) for 200 MP photos in `ImageViewer`; volume selector chips in `AnalyzerScreen` for USB/SD storage.
- **CI**: added GitHub Actions workflow (`.github/workflows/ci.yml`) running unit tests on push and PR.

## 0.1.5-beta — 2026-12-08

- **Remote media streaming**: tapping video or audio files on S3 streams directly to external players (VLC, MX Player, MPV, Samsung Video) via a 6-hour AWS SigV4 presigned URL with native seeking; SMB, SFTP, WebDAV, and FTP stream via a local loopback HTTP Range proxy (`127.0.0.1`) with random-access seek support.
- **Download progress & cancel**: opening non-streaming remote files now shows a progress dialog with percentage, transferred/total size, live speed, and a Cancel button that aborts the transfer cleanly.
- **S3 folder dates**: hide bogus `1 Jan 1970` dates when an entry has no modified timestamp (e.g. virtual S3 folders).

## 0.1.4-beta — 2026-12-08

- **S3 & WebDAV XML fix**: guard `DocumentBuilderFactory.setXIncludeAware(false)` against Android Harmony's `UnsupportedOperationException` ("This parser does not support specification \"Unknown\" version \"0.0\"").

## 0.1.3-beta — 2026-12-08

- **S3 fix**: replaced AWS SDK v2 (`apache-client`, which broke under Android R8 minification with `SdkTlsSocketFactory` / `commons-logging` errors) with a lightweight native OkHttp + AWS SigV4 client. Automatically infers region from the endpoint host (e.g. `ap-southeast-1`) and retries on bucket region hints, reports clear S3 XML error messages, streams uploads directly without buffering threads, and shrinks the APK by ~2 MB.

## 0.1.2-beta — 2026-12-08

- **Networking**: S3-compatible storage (AWS S3, MinIO, Cloudflare R2). Endpoint in host, access key in user, secret key in password, `bucket[/prefix]` in root; path-style requests, HTTPS toggle.
- **In-app updates**: check GitHub Releases from **Tools → Version** (plus a quiet daily check), download the APK over HTTPS, verify SHA-256 and signing certificate match, and hand off directly to Android's package installer.
- **UI & usability**: confirm single-item permanent delete in Trash; default conflict "Apply to all" off and keep file overwrite non-primary; fix dark-mode text editor caret, `ImageViewer` top insets/overflow, scrollable Tools/Onboarding/Operations sheets, color-keyed storage legend, single-tab chrome clutter, selection contrast, `ConnDialog` bottom sheet with inline validation, and `Analyzer` summary rows.
- **Security & bug fixes**: prevent symlink escape in archives and replace recursive deletes with non-symlink-following deletion; validate remote/trash/import paths against traversal; keep privileged previews in app-private cache; scope `FileProvider` paths and write grants; harden WebDAV XML parsing (XXE) and FTP server (Keystore-encrypted password, Wi-Fi-only bind, private notification); separate folder-merge vs file-overwrite conflict policies; guard remote/privileged self-overwrite and copy-into-self; fix S3 upload cancellation/rename and viewer/mDNS thread-safety.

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
