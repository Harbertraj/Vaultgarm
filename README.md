# Vaultgram 2.0
Open in Android Studio (Koala+), sync, run. 
## Telegram login (required before building)
1. Sign in at https://my.telegram.org, open **API development tools** and create an app.
2. Add these two lines to `local.properties` in the project root (never commit them):
   ```
   TG_API_ID=1234567
   TG_API_HASH=your_api_hash
   ```
3. Build, then log in inside the app with your phone number, login code and two-step password if you have one.

Files go to a private channel called "Vaultgram Storage". Files over 1.9 GB are split and re-joined on download.
Files backed up earlier with a bot still download, as long as the app keeps its old data and the bot still exists.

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

## 4.2: backup on your terms
- Nothing uploads until you say so. The app asks once; existing automatic backup is paused until you answer.
- **Backup & sync** screen (Cloud tab or Settings): photos, videos, music, documents, archives, APKs, other files, whole folders, single files.
- Device folder switches, schedule (hourly to weekly), Wi-Fi only, charging, low battery, size limit, new files only, encryption.
- Chip rows hide when you swipe up and return when you swipe down.

## 4.3: a full file manager in the Cloud tab
- **Folders inside folders.** Create, rename, move and delete folders at any depth. Deleting a folder keeps its files and moves them up one level.
- Folder rows with file counts and sizes, a breadcrumb bar, and Back goes up one folder.
- **Upload here** puts files straight into the folder you are in.
- Tap a file to open it. The menu also has Share, Rename, Move, Details, Vault and Trash.
- Filter by type (photos, videos, music, documents). Searching inside a folder also looks in its sub-folders.

## 3.0: file manager, Telegram setup, MiXplorer-class tools
**First run**: a 4-step welcome wizard. Log in with your Telegram account, then allow file access.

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
## 4.1: MiXplorer-style one-tap selection
Long-press any file or folder. A scrollable action bar appears at the bottom and every action is one tap, no nested menus:
- **Copy, Cut, Copy to…, Move to…** (folder picker), Delete, Rename / Batch rename, Share
- **Compress** to ZIP, TAR, TAR.GZ or 7Z; **Extract here** and **Extract to…** (ZIP, 7Z, RAR, TAR, GZ, BZ2, XZ)
- **Open with**, **Open as** (text, image, audio, video, PDF, archive, other app), **Set as** (wallpaper / contact photo)
- **Properties** (with MD5 / SHA-1 / SHA-256), **Copy path**, **Copy name**, **Duplicate**, **Create link** (symlink)
- **Home shortcut** (pins a folder to your launcher), **Bookmark**, **Hide from gallery** (.nomedia), **Hide / unhide**
- **Permissions** (r/w/x), **Change date**, **Compare** two files, **Encrypt / Decrypt** (AES-256-GCM, uses your Settings passphrase, .vgenc files)
- **To Telegram**, Delete forever, Secure delete

Top selection bar: Select all, **Invert selection**, **Select by pattern** (`*.jpg, IMG_*`).
Folder menu: **Go to path**, **Filter this folder**, type chips (Folders, Images, Videos, Audio, Documents, Archives, APKs), Refresh, **Folders first**, show/hide thumbnails and details, grid size.
Pasting into a folder that has the same names asks **Keep both / Replace / Skip** (folders merge).
- Permissions and symlinks may be refused by Android on shared storage. They work in app folders and on rooted phones.
- Not included: dual-pane view, ringtone setting, audio tag editor, built-in terminal.
This version has never been compiled. Build it in Android Studio and fix any errors it reports.
