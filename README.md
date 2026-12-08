# nFile

An Android file manager optimized for Galaxy S26 (arm64, sideload). Built with Kotlin, Compose, and Material 3. Requires Android 11+ (`minSdk 30`, `targetSdk 36`).

## Build

```sh
./gradlew :app:assembleRelease   # app/build/outputs/apk/release/app-release.apk
./gradlew :app:testDebugUnitTest
```

The first build runs `native/build-7zz.sh` through the `build7zz` task. It compiles 7-Zip 26.04 with the NDK into `app/src/main/jniLibs/<abi>/lib7zz.so` with 16 KB page alignment. Release builds include only `arm64-v8a`; debug builds also include `x86_64` for emulators.

Release signing reads these settings from `local.properties` (excluded from Git):

```properties
nfile.keystore=nfile-release.jks
nfile.keystore.password=...
nfile.key.alias=nfile
nfile.key.password=...
```

Back up `nfile-release.jks` and `local.properties`. Losing the signing key prevents updates over existing installations; users would need to uninstall first.

## Baseline Profile

```sh
ANDROID_SERIAL=<device> ./gradlew :app:generateReleaseBaselineProfile
# On an x86_64 emulator:
ANDROID_SERIAL=emulator-5554 ./gradlew -Pnfile.emulator :app:generateReleaseBaselineProfile
```

Generated profiles are stored in `app/src/release/generated/baselineProfiles/` and committed to Git. Regenerate them after major UI changes. If the device has an nFile installation signed with a different key, uninstall it first.

## Project structure

- `fs/` — local listings, storage volumes, categories and filename search through MediaStore, archives through 7zz (`SevenZip`, `Archive`), content search, storage analysis, and per-volume trash
- `priv/` — Shizuku (user service running as shell) and root (`su`) access to Android/data, Android/obb, and `/`
- `net/` — `RemoteFs` (SMB/smbj, SFTP/JSch, FTP+FTPS/commons-net, WebDAV/OkHttp, plus `LocalStore`), saved connections with Android Keystore-encrypted passwords, and an FTP server (Apache FtpServer)
- `ops/` — operation queue (copy/move/delete/import/extract/compress) and foreground service
- `ui/` — phone layout with four navigation tabs; wide layout at ≥ 840dp with a sidebar and dual panes for DeX; image/text/PDF viewers; search and analysis
- `mockup/index.html` — UI design mockup covering all planned stages

## Keyboard shortcuts (DeX)

| Key | Action |
|---|---|
| Tab / Ctrl+Tab | Switch pane / switch tab |
| Ctrl+T / Ctrl+W | New tab / close tab |
| Ctrl+L / Ctrl+F | Enter path / search |
| F2 / F5 / F6 / F7 | Rename / copy to other pane / move to other pane / create |
| Del / Shift+Del | Move to trash / delete permanently |
| Ctrl+A / C / X / V | Select all / copy / cut / paste |
| Backspace / Alt+↑ / Alt+← | Parent folder / parent folder / back |
| Enter / Alt+Enter / Space | Open / properties / toggle selection |

Filename search uses MediaStore rather than maintaining a separate index. On Android 11+, storage writes pass through FUSE, which integrates with MediaStore indexing.

## Archives

Browse archives like folders: 7z, ZIP (including AES), RAR/RAR5, tar, gz, bz2, xz, zstd, iso, cab, and APK/JAR contents. A `.tar.gz` or `.tar.zst` opens as a single `.tar` file; open that file to browse its contents. Create ZIP or 7z archives with optional AES-256 password protection. Archive passwords stay in memory only while the app is running.

## Android/data, Android/obb, and root

- **Shizuku**: install and start Shizuku through wireless debugging or adb, then open **Tools → Shizuku** and grant permission.
- **Root**: open **Tools → Root**. Root access activates only if `su` grants UID 0.

These locations have no trash: deletion is always permanent and requires confirmation. Copy conflicts automatically use a numbered name such as `name (1)`.

## Networking

Open **Network → Add** to add SMB (share name required), SFTP, FTP, FTPS, WebDAV, or S3-compatible connections. **Test** checks login and directory listing without saving. Servers appear in the wide-layout sidebar; F5/F6 work between the phone and servers, or between two servers.
- S3-compatible storage (AWS S3, MinIO, R2): endpoint in host, access key in user, secret key in password, bucket and optional prefix in root (`bucket[/prefix]`). Uses path-style requests; disable HTTPS for plain-HTTP endpoints.

- Cross-source copy/move uses the same operation queue, with conflict handling, pause, and cancel. Moving deletes the source only after the file reaches its destination.
- Server deletion is always permanent and requires confirmation.
- Opening a remote file downloads it to the cache before opening it.
- SFTP saves the host key on first connection (`files/known_hosts`) and rejects changed keys. Only password login is supported.
- Automatic discovery finds SMB/SFTP servers advertising through mDNS (Samba, NAS, macOS). Add Windows PCs manually by IP address.
- **FTP server**: open **Network → Share phone with PC**. Connect to `ftp://<phone-IP>:2121` with username `nfile` and the password generated per installation. Passive ports: 2122–2130. Traffic is not encrypted; turn the server off after use.

## Third-party licenses

`app/src/main/assets/licenses.txt` contains component details, Apache NOTICE content, and license texts (Apache 2.0, MIT, BSD/ISC, Bouncy Castle, and 7-Zip with LGPL 2.1). View it through **Tools → Open source licenses**. Dependency `META-INF/LICENSE*` and `NOTICE*` files are excluded during packaging because their paths conflict; their content is included in the asset instead. **Update this asset whenever dependencies are added or upgraded.**

## Releases

1. Increment `versionCode` and `versionName` in `app/build.gradle.kts`, then add an entry to `CHANGELOG.md`.
2. Run `./gradlew :app:testDebugUnitTest :app:assembleRelease`.
3. Upload `app-release.apk` as `nfile-<version>.apk` to GitHub Releases and use the corresponding notes from `CHANGELOG.md`.

## License

nFile's own code is licensed under MIT (`LICENSE`). Third-party components retain their own licenses; see `app/src/main/assets/licenses.txt`.
