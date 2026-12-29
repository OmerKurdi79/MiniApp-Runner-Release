---
name: headless-plugin-builder
description: Package standalone native engines (Go, Rust, C/C++ binaries compiled for Android) as tiny, icon-free Headless Plugin APKs for MiniApp Runner (Android) using GitHub Actions — zero Android Studio or manual coding required. Activate when a user wants a Termux-free native engine plugin (like TorrServer or a custom localhost HTTP backend) paired with a MiniApp HTML/CSS/JS UI.
---

# Headless Plugin Builder Skill

MiniApp Runner keeps its core APK lean by running heavy native engines from optional, **icon-free Headless Plugin APKs** instead of bundling them inside the main app.

- **Mirror rule**: Keep `/sdcard/Download/antigravity/.agents/skills/headless-plugin-builder/SKILL.md` and `/sdcard/Download/Antigravity/skills/headless-plugin-builder/SKILL.md` identical.
- **When to use Termux instead**: Use **Termux** first for Python/Node scripts, frequently changing CLI tools, or fast prototyping. Use a **Headless Plugin APK** when a standalone compiled binary (`arm64-v8a` / `armeabi-v7a`) should run smoothly without Termux (especially on Android TV or for everyday users).

## How MiniApp Runner Discovers & Runs Plugins

1. **Discovery**: Runner queries `PackageManager` for intent action `com.omerkurdi.miniapprunner.PLUGIN` across `<receiver>`, `<service>`, and `<activity>` filters (no launcher icon required).
2. **Manifest**: Reads `assets/plugin_manifest.json` directly via `PackageManager` without executing plugin code:
   ```json
   {
     "schemaVersion": 1,
     "id": "torrserver",
     "name": "TorrServer Engine",
     "version": "MatriX.153",
     "binary": "libtorrserver.so",
     "defaultPort": 8090
   }
   ```
3. **Binary packaging**:
   - Place the executable inside `app/src/main/jniLibs/<abi>/lib<id>.so` with `useLegacyPackaging = true` (`android:extractNativeLibs="true"`).
   - Verify `16 KB` page-size alignment (`Align 0x4000`) via `llvm-readelf -l` (compatible with both new `16 KB` Android 15/16 phones and older `4 KB` Android TV boxes).
   - Use a unique `applicationId` such as `com.omerkurdi.miniapprunner.plugin.<owner>` so different builds never collide on signature.
4. **Trust & Lifecycle**:
   - Runner checks the plugin APK's signing certificate **SHA-256** fingerprint.
   - Non-official plugins show **Approval Required** under **Settings → Headless Plugins** until explicitly approved by the user; if the signature ever changes on update, Runner blocks launch (`plugin_signature_changed`) until re-approved.
   - Headless plugins run zero background processes when idle. Runner launches the binary via `ProcessBuilder` with no shell invocation and handles stop/uninstall (`REQUEST_DELETE_PACKAGES` → `ACTION_DELETE`).

## Fast Build Path (GitHub Actions Template)

1. Fork or use the template repo (`OmerKurdi79/MiniApp-Runner-Plugin-Template` — no Android Studio required).
2. Go to **Actions → Build Headless Plugin APK → Run workflow**.
3. Pick `TorrServer` (default) **or** supply a custom engine (`custom_plugin_id`, `custom_plugin_name`, `custom_binary_url`, optional `custom_default_port`), and select ABI (`arm64-v8a`, `armeabi-v7a`, or `both`).
4. Install the generated APK, then approve it in **MiniApp Runner → Settings → Headless Plugins**.
5. Pair it with a tiny HTML/CSS/JS MiniApp that talks to the engine over `http://127.0.0.1:<port>`.

> **In-place updates**: If no signing secrets are set, GitHub Actions generates a fresh key per run (uninstall the old plugin once before installing a rebuild). To update in-place cleanly, store a keystore in `PLUGIN_KEYSTORE_BASE64`, `PLUGIN_STORE_PASSWORD`, `PLUGIN_KEY_ALIAS`, and `PLUGIN_KEY_PASSWORD`.
