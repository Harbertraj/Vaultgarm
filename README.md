# Vaultgram 2.0
Open in Android Studio (Koala+), sync, run. In Settings paste your Telegram bot token + channel ID.
Big files are split into 19 MB parts (bot API limits) and re-joined on download.

## What's new in 2.0
**Cloud tab**
- Your own folders: create, rename, delete, move files in/out (single or multi-select).
- Favourites (star), Trash with restore / delete forever / empty (auto-purged after 30 days).
- Sort: recently backed up, newest, oldest, largest, name. Long-press to multi-select.
- Download restores files into Pictures/Movies/Music/Download `/Vaultgram` (Android 10+).

**Photos tab**
- Library / Albums / Favourites / Trash views.
- Albums you create: new, rename, delete, cover thumbnails, add many at once, remove from album.
- Trash view for the device bin (Android 11+): restore or delete forever.
- "On this day" memories from earlier years.
- Long-press to multi-select: favourite, album, back up, vault, trash.

**Extras**
- Zero-knowledge encryption: AES-256-GCM (1 MB authenticated blocks, PBKDF2-SHA256) before upload. Telegram only sees `vg-xxxx.enc`.
- Private Vault: PIN-gated, always encrypted; moves the original to device Trash after upload; auto-locks when you leave the app.
- Free up space (Files tab): one tap moves already-backed-up photos/videos to Trash (30 days to undo).
  Only items whose cloud copy still exists are offered.
- Index backup: export/import the file list, or send it to your channel (encrypted if a passphrase is set).

## Notes
- The encryption passphrase is stored on-device in app preferences. Lose it and encrypted files are unrecoverable.
- Changing the passphrase does not re-encrypt old files.
- The vault PIN only gates the UI; the passphrase is what protects the data.
- Trash in Cloud only hides entries; the copy stays in your Telegram channel.
- Moving an already-backed-up (unencrypted) photo to the Vault uploads a new encrypted copy; delete the old copy in Telegram if you want it gone.

## 3.0: file manager, Telegram setup, MiXplorer-class tools
**First run**: a 4-step welcome wizard. Paste a bot token, the app verifies it, finds your channel automatically,
sends a test message, then asks for file access. (Phone-number sign-in needs TDLib and is not included.)

**Files tab is now a full file manager**
- Browse all storage (internal + SD/USB), breadcrumbs, tabs, list/grid, sort, hidden files, bookmarks, recents, quick access.
- Copy / cut / paste with progress and cancel, rename, batch rename ({n} {name} {ext}), new file/folder.
- Recycle Bin (30 days), permanent delete, secure delete (overwrite).
- ZIP create/extract, 7z, RAR, TAR, TAR.GZ / BZ2 / XZ, GZ, BZ2, XZ extract, archive browser (zip, 7z, rar).
- Built-in text editor with find, image gallery, audio and video player, PDF viewer.
- Properties with MD5 / SHA-1 / SHA-256, share, open with, APK install.
- Search with type, size and date filters. Storage analyzer. Duplicate finder.
- Apps manager (open, back up APK, app info, uninstall).
- Wi-Fi share: read-only web server with a random link code.
- Network & cloud: FTP, SFTP, SMB, WebDAV, Dropbox, Google Drive, OneDrive and a root file system (browse, download, upload, rename, delete, new folder).
- FTP server: share this phone's files with any FTP client over Wi-Fi (login required).
- Any file can be backed up to Telegram, with optional encryption.
- Themes: accent colour, light/dark/system, AMOLED black.

**4.0 notes**
- Cloud drives sign in through your browser and need *your own* app credentials (Dropbox app key, Google Drive desktop OAuth client ID + secret, OneDrive client ID). The in-app help text lists the exact steps. Redirect URI: `http://localhost:53682/`.
- Root explorer only works on a rooted phone (it uses `su`).
- SFTP does not check the server's host key.
- Not included: phone-number Telegram sign-in (needs TDLib).
This version has never been compiled. Build it in Android Studio and fix any errors it reports.
