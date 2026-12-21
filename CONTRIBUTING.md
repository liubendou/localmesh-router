# Contributing to LocalMesh Router

Contributions to the Rust engine, Android Compose UI, MeshVerse LAN web apps, and AIBridge QA automation are welcome!

## Prerequisites
- **Rust**: `rustup` + `aarch64-linux-android` target (`rustup target add aarch64-linux-android`)
- **Android**: JDK 17/21, Android SDK (API 35), Android NDK r27+ (`ANDROID_NDK_HOME` or `$ANDROID_HOME/ndk/<ver>`)
- **Optional (Recommended)**: [AIBridge MCP (`liubendou/aibridge`)](https://github.com/liubendou/aibridge) for 1-call build/install/screenshot loops, 24-point static audits, and 16KB ELF64 APK checks without Android Studio.

## Local Development Workflow

```bash
# 1. Run Rust unit & integration tests (21 tests)
cargo test --workspace

# 2. Cross-compile 16KB-aligned libmesh_router.so for Android arm64-v8a
./scripts/build-android-rust.sh --yes

# 3. Run Android unit tests (24 tests) & build debug APK
cd android && ./gradlew testDebugUnitTest assembleDebug --no-daemon

# 4. Run full verification (including AIBridge security & 16KB APK audits if installed)
cd .. && ./scripts/verify-all.sh --yes --json
```

## Pull Request Checklist
- Keep `cargo test --workspace` and `./gradlew testDebugUnitTest --no-daemon` green with zero warnings.
- Never commit secrets, personal IPs, Wi-Fi SSIDs, `.apk` files, or compiled `.so` binaries.
- Maintain `aib_security_audit` = 0 CRITICAL / 0 HIGH and `aib_apk_audit` = 16KB ELF64 PASS.
- Keep `AGENTS.md` and `skills/localmesh-router/SKILL.md` in sync if build flags or JNI entrypoints change.
