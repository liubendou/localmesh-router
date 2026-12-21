# Benchmarks & Reproducible Verification

Every number cited in `README.md` comes from real commands executed on `localmesh-router` v0.4.0 using **AIBridge v3.4.0** on Linux x86_64 + an unrooted Android 16 phone (`arm64-v8a`).

## 1. Real Measured Build, Test & Audit Telemetry (v0.4.0)

| Metric | Measured Result | Verification Command |
| :--- | :--- | :--- |
| **Rust Engine Test Suite** | **21 / 21 PASS** (0 warnings) | `cargo test --workspace` |
| **Android Kotlin Unit Tests** | **24 / 24 PASS** (0 warnings) | `cd android && ./gradlew testDebugUnitTest --no-daemon` |
| **Incremental Debug APK Build** | **8s** (`aib_speedup` tuned Gradle 9.2.0) | `cd android && ./gradlew assembleDebug --no-daemon` |
| **AIBridge 24-Point Static Audit** | **100 / 100** (`0 CRITICAL / 0 HIGH / 0 MEDIUM / 0 LOW`) | `aib_security_audit` / `aibridge audit ./android --json` |
| **AIBridge 16KB ELF64 + ZIP APK Audit** | **9 / 9 64-bit `.so` PASS** (`libmesh_router.so` = 12.3 MiB, `elf_min_p_align = 16384`, `zip_16k_ok = true`) | `aib_apk_audit` / `aibridge apk-audit ./android/app/build/outputs/apk/debug/app-debug.apk --json` |
| **End-to-End Live Proxy Probe (Unrooted Android 16)** | Google HTTP 204 in **580ms**, Telegram HTTP 302 in **1.38s**, direct domestic IP in **46ms**, hotspot client LAN RTT **10.7ms** (0% loss) | `curl -x socks5h://127.0.0.1:1080` over ADB port-forward & hotspot client ping |
| **Android Studio IDE Launches Required** | **0** (100% terminal + AIBridge MCP) | Built end-to-end via `aibridge-mcp` (`--profile studio`, 23 tools) |

## 2. Reproduce Locally in One Command

```bash
chmod +x scripts/build-android-rust.sh scripts/verify-all.sh benchmarks/run_local_bench.sh
./benchmarks/run_local_bench.sh --yes --json
```
