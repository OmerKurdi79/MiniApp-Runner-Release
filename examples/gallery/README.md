# Gallery

A fast, offline-first local photo gallery and image editor MiniApp for **MiniApp Runner**, built **100% pure native** on the built-in MediaStore and filesystem bridge — zero Shizuku, zero Termux, zero ads.

## Features

- **Native MediaStore Scanning:** Discovers images directly via `queryMediaAsync()` and `getMediaStoreVersionAsync()` with fast cached thumbnails (`getThumbnailUrl()`).
- **Folders, Favorites & Hidden Items:** Browse by folder, favorite photos, hide individual images or folders, respect `.nomedia`, and restore hidden items anytime from Settings.
- **Multi-Select Actions:** Long-press or toggle select mode to hide or delete multiple photos/folders at once.
- **Fullscreen Viewer:** Swipe between photos, rotate, favorite, open in an external app (`openFile()`), share (`shareFile()`), inspect photo details, or delete (`deleteFileAsync()`).
- **Built-In Photo Editor (Draw First, Then Crop):** Opens straight into **Draw** mode (`Pen`, `Highlight`, `Eraser`, `Arrow`, `Box`, `Text`, colors, brush size, undo/clear, pinch-zoom & pan) alongside a free 4-side **Crop** tool, saving directly via native `writeFileBase64()`.
- **AMOLED Dark UI:** Pure black `#000000` styling with subtle amber accents, customizable grid columns (`2`/`3`/`4`), sort order (`New`/`Old`/`A–Z`/`Size`), format badges, and thumbnail cache clearing.

## Screenshots

| Folders | Multi-Select | Settings | Viewer | Photo Editor |
| :---: | :---: | :---: | :---: | :---: |
| ![Folders](screenshots/01-folders.jpg) | ![Multi-Select](screenshots/02-select.jpg) | ![Settings](screenshots/03-settings.jpg) | ![Viewer](screenshots/04-viewer.jpg) | ![Photo Editor](screenshots/05-editor.jpg) |

## How to Install

1. **Download this folder:**
   - **1-tap folder ZIP:** [Download `gallery`](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/gallery) (or use **Code → Download ZIP** on the repo page).
2. **Copy these files into a subfolder on your phone:**
   ```text
   /sdcard/Download/MiniApps/APPs/gallery/
     ├── index.html
     └── icon.png
   ```
   *(You can skip or delete `README.md` and `screenshots/` — they're just for GitHub.)*
3. Open **MiniApp Runner** and launch **Gallery**. Grant storage/media access if prompted so MediaStore can index your photos.
