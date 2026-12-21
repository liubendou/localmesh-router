# AGENTS.md

Coding-agent playbook for **LocalMesh Router** (Rust JNI + Android Jetpack Compose + AIBridge MCP).

## Quick Commands (Non-Interactive)
- Rust unit & integration tests (21 tests): `cargo test --workspace`
- Build 16KB-aligned `arm64-v8a` `libmesh_router.so`: `./scripts/build-android-rust.sh --yes --json`
- Android unit tests (24 tests): `cd android && ./gradlew testDebugUnitTest --no-daemon`
- Build lean 20.3 MiB R8 `arm64-v8a` release APK: `cd android && ./gradlew assembleRelease --no-daemon`
- Run full verification suite: `./scripts/verify-all.sh --yes --json`
- Recommended AIBridge MCP checks (install via `https://github.com/liubendou/aibridge`):
  - `aibridge audit ./android --json` (must stay 100/100, `0 CRITICAL`, `0 HIGH`)
  - `aibridge apk-audit ./android/app/build/outputs/apk/debug/app-debug.apk --json` (must report `all_16kb_aligned: true`)
  - `aibridge run ./android --json` (1-call ABI-filtered build, install, launch, screenshot & crash check)

## Repository Map
- `Cargo.toml` — Root Rust workspace manifest (`v0.5.0`)
- `.cargo/config.toml` — Mandatory 16KB ELF64 page-size linker flag for `aarch64-linux-android`
- `rust/crates/mini-reality-xhttp/` — Pure-Rust `VLESS + XHTTP(stream-one) + HTTP/2 + XTLS-REALITY` client with 2-tunnel pool & H2 `PING` heartbeat
- `rust/crates/mesh-router-ffi/` — Unified JNI library (`libmesh_router.so`): mixed proxy `:1080`, smart router rules, PAC `:8088`, subnet-aware mDNS, LocalMesh QUIC `:7777` + MeshVerse `:7788`/`:7443`
- `android/` — Pure Jetpack Compose Material 3 Android app (4 tabs, ForegroundService, `MediaStore.Downloads` exporter, Share Sheet receiver)
- `scripts/` — Portable NDK cross-build & `--json` verification scripts
- `benchmarks/` — Reproducible local verification & AIBridge build/audit telemetry
- `skills/localmesh-router/SKILL.md` — Installable Agent Skill (`npx skills add liubendou/localmesh-router`)

## Engineering Redlines
- Never commit subscription URLs, UUIDs, REALITY keys, personal IPs, Wi-Fi SSIDs, `.so` binaries, or `.apk` artifacts.
- Never hardcode machine-specific `/home/...` paths in `Cargo.toml`, `.cargo/config.toml`, or Rust `include_str!`.
- Keep `android:usesCleartextTraffic` unset/false, use `collectAsStateWithLifecycle()`, `@Immutable` + `ImmutableList`, and avoid `GlobalScope`.
- Keep all 64-bit native `.so` libraries 16KB ELF64 + ZIP aligned (verify via `aib_apk_audit`).
- When updating JNI method signatures or CLI flags, sync `AGENTS.md`, `README.md`, and `skills/localmesh-router/SKILL.md`.
