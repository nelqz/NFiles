# NFiles

A fast, minimal file manager for Android with a custom dark, sharp-edged UI — built with the Android framework only (no AppCompat/AndroidX).

## Features

- Browse internal storage, SD/USB volumes and `/` — list or grid view, sort by name/size/date/type, in-folder search and global search
- Multi-select (long-press, range select), pull-to-refresh, thumbnails for images
- Copy / cut / paste with conflict handling (keep both, replace, skip) and progress + cancel
- Permanent delete (no trash), batch rename, favorites, recents, home-screen favorites widget
- Built-in text editor for text/code files — syntax highlighting, line numbers, undo/redo, find & replace, go-to-line, multiple encodings, draft autosave
- Media previews: pinch-zoom images (animated GIFs included), video, audio playlist, PDF pages, EPUB chapters, Office document text
- Archives: create ZIP (plain or AES password), 7Z (plain or password) and tar.gz; extract ZIP/7Z/RAR/tar and more, incl. password-protected ZIP/7Z
- Network places: FTP, SFTP (password or SSH key, trust-on-first-use host keys), SMB, WebDAV and Dropbox (token)
- Installed-apps manager: open, app info, extract APK (incl. splits), open data folder, uninstall
- Storage analyzer: largest files and duplicate finder
- Security: optional PIN app lock and an AES-GCM encrypted vault
- Privileged access via root (`su`) or Shizuku for `Android/data` and `Android/obb`

## Privileged access

Android blocks other apps' `Android/data` and `Android/obb`. On a rooted device NFiles uses `su` automatically; otherwise grant Shizuku permission (the app prompts when you enter those folders) and browsing, opening, copying and deleting there work as normal.

## Building

Open the project in AIDE+ and build the `debug` variant, or with Gradle:

```sh
./gradlew assembleDebug
```

Dependencies (see `app/build.gradle`): zip4j, Apache Commons Compress/IO, Commons Net, JSch, jcifs-ng (SMB), Shizuku API/provider.

## Requirements

- Android 7.0 (API 24) or newer
- "All files access" permission for full-storage browsing (older Android: storage permissions)
- Optional: root or Shizuku for `Android/data` and `Android/obb`

## License

Personal project — no license specified.
