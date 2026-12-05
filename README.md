# SecureText - Desktop File Encryption

A Java desktop app that encrypts **text, images, videos, documents (PDF, Word, ...) and whole folders**
with **AES-256-GCM**. Everything happens on your computer. Built with plain Java 21 and Swing: no
external libraries.

## Features
- **Five tools:** Text, Images, Videos, Files (any file type), Folders (a folder or several files as one package)
- **Drag and drop**, progress bar, cancel, preview, and "Save as..." for every result
- **Password and/or key file** protection, with a password strength meter
- **History log** of every operation (never stores passwords or file contents)
- **Light and dark mode**; the layout adapts down to 900 px wide
- Large files are encrypted in 1 MB chunks, so even big videos use little memory

## Requirements
JDK 21 (or 17+) with `javac`. For packaging also `jar` and `jpackage` (both included in a JDK).

## Build and run
Run from the project root.

Linux / macOS:
```
./build.sh       # compiles into ./out
./run-gui.sh     # starts the app
```
Windows:
```
build.bat
run-gui.bat
```
Manual: `javac -d out src/*.java` then `java -cp out SecureTextApp`

## Using it
A sidebar switches between **Text, Images, Videos, Files, Folders, History, Settings**.
Each tool page has an **Encrypt / Decrypt** toggle:
1. Drag a file onto the window (or click the drop box).
2. Enter a password (twice when encrypting) and/or choose a key file.
3. Press Encrypt or Decrypt, then **Save as...**

| Tab | Accepts |
|---|---|
| Text | `.txt` |
| Images | png, jpg, jpeg, gif, bmp |
| Videos | mp4, mkv, avi, mov, webm, wmv, flv, m4v |
| Files | PDF, Word, Excel, PowerPoint, ODF, RTF, CSV, ZIP... any file type |
| Folders | a folder, or several files/folders, packed and encrypted as ONE file. Unpacking never overwrites an existing folder (`Photos (2)` is used instead) |

Encrypted files get the extension `.stxt` and remember their original type. A `.stxt` file can be
decrypted from any tab.

### Key files
A key file is a second secret. Use it with a password (both required) or instead of one. Create one
with **Create new** next to the key-file box or in Settings. SecureText never overwrites an existing key
file. **Back it up: without it, files protected by it cannot be opened.**

### History log
Operations are recorded in `~/.securetext/history.tsv` (change the folder with `-Dsecuretext.home=...`)
and shown on the History page. It stores time, action, tab, file name, size, outcome, duration and
error text, never passwords, key files or contents. The newest 5000 entries are kept.

## Security design
- AES-256-GCM in 1 MB chunks. Each chunk has its own nonce; the file header and a "last chunk" flag are
  authenticated, so edits, truncation, appended data and reordered chunks are detected.
- Key = PBKDF2-HMAC-SHA256 (600,000 iterations, random 16-byte salt per file) over the password plus the
  SHA-256 of the key file. The iteration count is stored in the file, so it can be raised later.
- A wrong password or damaged file gives an error and **no output file**. Results are written to a
  temporary file first and only moved into place after every chunk verified.
- Folder archives are zips inside the encryption. Unpacking rejects any entry that would escape the chosen
  folder ("zip-slip"); symbolic links are skipped, never followed.
- An encrypted image is deliberately not a viewable picture; it is random-looking data.
- A lost password or key file cannot be recovered.
- While a result waits to be saved it sits in the system temp folder. A folder is zipped to a temp file
  first, so allow about 2-3x its size in free disk space.
- Videos show file details instead of a preview (Swing cannot play video).

**Limitations:** this is a learning project and has not been independently audited. Do not rely on it for
high-stakes secrets.

## Project layout
| File | Role |
|---|---|
| `SecureTextApp` | Window: sidebar, pages, theme switch, compact mode |
| `FileOperationPanel` | One reusable screen (tab x Encrypt/Decrypt): drop zone, password, key file, progress, preview, save |
| `HistoryPage`, `SettingsPage` | History table and Settings page |
| `Theme`, `Ui` | Light/dark palettes and the custom-painted widgets |
| `FileCrypto` | Streaming chunked AES-GCM for any file, `.stxt` format, key files, folder mode |
| `Archiver` | Zips folders and unpacks them safely |
| `HistoryLog` | Persistent operation log |
| `KeyManager`, `EncryptionManager` | Key derivation (PBKDF2) and shared crypto constants |

## Installable app (no Java needed on the target PC)
```
./package.sh app-image     # runnable folder with a bundled Java runtime -> installer/
./package.sh               # native installer for this OS (.deb/.rpm on Linux, .dmg on macOS)
package.bat                # Windows installer (.exe/.msi; needs the WiX Toolset); `package.bat app-image` needs nothing extra
```
Build installers on the OS you are targeting.

## Tests
```
./test.sh      # test.bat on Windows
```
1. `CryptoTests` (engine, 64 MB heap): round trips, wrong password, tampering, truncation, appended data,
   reordered chunks, key files, older-format compatibility, folders, zip-slip, symlinks, cancel clean-up,
   history log.
2. `UiSmokeTest` (headless, no display needed): drives the real screens like a user, with
   encrypt -> save -> decrypt -> save compared byte for byte for every tab, plus validation messages,
   key files, folder unpacking and history. Add `-Dshots=<folder>` to its `java` line in `test.sh` to
   also write screenshots.
