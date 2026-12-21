---
name: localmesh-router
description: >-
  Build, cross-compile (16KB ELF64 Rust JNI), audit, and deploy LocalMesh Router
  (Android 5GHz soft-router + offline LocalMesh QUIC & MeshVerse LAN hub) using
  AIBridge MCP without opening Android Studio. Use when setting up an Android
  Rust+Compose project, building 16KB-aligned JNI libraries, or verifying unrooted
  Android apps with AIBridge (aib_run, aib_security_audit, aib_apk_audit).
---

# LocalMesh Router + AIBridge Build & QA Skill

## When to Use
- The user wants to build, modify, test, or deploy `liubendou/localmesh-router`.
- The user wants a reference workflow for compiling a **16KB ELF64-aligned Rust JNI `.so` + Jetpack Compose Android app** and auditing it on an **unrooted Android 8–16 phone** with [AIBridge MCP](https://github.com/liubendou/aibridge).

## Prerequisites
Install AIBridge MCP in Claude Code / Cursor / Codex / Antigravity:
```bash
pip install aibridge
claude mcp add aibridge -- aibridge-mcp
```

## Non-Interactive Build & Verification Loop
1. Run Rust workspace tests (21 tests):
   ```bash
   cargo test --workspace
   ```
2. Cross-compile 16KB-aligned `libmesh_router.so` (`arm64-v8a`, zero hardcoded NDK paths):
   ```bash
   ./scripts/build-android-rust.sh --yes --json
   ```
3. Run Android unit tests (24 tests) and assemble a non-`testOnly` debug APK:
   ```bash
   cd android && ./gradlew testDebugUnitTest assembleDebug --no-daemon
   ```
4. Verify quality & Google Play API 35+ compliance with AIBridge MCP tools (or CLI):
   ```bash
   aibridge audit ./android --json
   aibridge apk-audit ./android/app/build/outputs/apk/debug/app-debug.apk --json
   ```
   Or run everything in one command:
   ```bash
   ./scripts/verify-all.sh --yes --with-apk --json
   ```

## Pitfalls to Avoid
- **Never** pass `-Pandroid.injected.build.abi=arm64-v8a` when building a sideloadable APK for manual install — AGP injects `android:testOnly="true"`. Use plain `./gradlew assembleDebug --no-daemon`.
- **Never** assume an unrooted Android phone's `VpnService` or Termux can transparently hijack hotspot tethering traffic (`wlan2 -> wlan0`); Android's `netd` isolates tethering routes from `tun0`.
- **Never** hardcode NDK paths in `.cargo/config.toml` or commit `android/app/src/main/jniLibs/*.so`.
