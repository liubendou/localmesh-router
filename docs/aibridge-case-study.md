# Case Study: Building, Slimming & Auditing LocalMesh Router End-to-End with AIBridge MCP v3.5.0 (0 Android Studio Launches)

This document records the exact, same-machine engineering telemetry from building **LocalMesh Router (`v0.1.0` -> `v0.5.0`)** on a stock, locked-bootloader, **unrooted Android 16 phone** without opening Android Studio once — and how real-world friction during `v0.1.0`–`v0.4.0` directly drove [**AIBridge `v3.5.0`**](https://github.com/liubendou/aibridge).

---

## 1. Real Same-Machine Before vs. After Measurements

| Engineering Metric | Before | After (`AIBridge v3.5.0` + `v0.5.0`) | Delta |
| :--- | :---: | :---: | :---: |
| **Gradle Debug Build Time (JDK 21)** | `30.27s` (cold unoptimized) | **`6.88s`** warm / **`2.59s`** cached clean / **`0.81s`** inc | **4.4× – 37.4× faster** |
| **APK Size & DEX Count** | `54.00 MiB` (`10 DEX`, `14.71 MiB` non-arm64 bloat) | **`20.30 MiB`** (`1 DEX`, `arm64-v8a` + R8) | **−62.4% size · −90% DEX** |
| **Static Security & Compose Audit** | Manual review | **`100 / 100`** (`0 CRITICAL · 0 HIGH · 0 MED · 0 LOW`) | 24-point gate |
| **Binary Manifest & 16KB ELF64 Check** | Missed `testOnly` & `x86_64` bloat until manual test | **`5 / 5` 16KB PASS · `test_only=false` · `sideloadable=true`** | Pure-Python AXML + ELF64 |
| **Android Studio Launches** | Required (~3 GB RAM) | **`0`** | 100% terminal + MCP |

---

## 2. Exact AIBridge v3.5.0 Tools Used & How Field Bugs Improved AIBridge

| Phase | AIBridge v3.5.0 Tool (`--profile studio`) | Real Outcome & v3.5.0 Enhancement |
| :--- | :--- | :--- |
| **1. Env & Native JNI Check** | `aib_env_doctor` | Verified JDK 21, Android SDK, and (new in v3.5.0) **`native_jni` check** confirming NDK `29.0.14206865`, `rustc`/`cargo`, and `aarch64-linux-android` target. |
| **2. Project Scaffold** | `aib_project_scaffold` | Generated AGP 9.0.1 + Compose M3 + Edge-to-Edge UDF app in 1 call. v3.5.0 adds **`with_rust_jni=True`** generating a 100/100 audited 16KB Rust JNI template out of the box. |
| **3. Build Speedup** | `aib_speedup` | Cut Gradle build from **`30.27s` -> `6.88s`** (`2.59s` cached clean, `0.81s` incremental). |
| **4. Static Audit** | `aib_security_audit` | Scored **100 / 100** (`0` findings across all 24 security, lifecycle, Compose stability, and R8 rules). |
| **5. Binary AXML + 16KB Audit** | `aib_apk_audit` | Pure-Python binary AXML parser (new in v3.5.0) catches `APK-05-TEST-ONLY` and `APK-06-EMULATOR-ABI-BLOAT`, guiding our **54.0 -> 20.3 MiB** slimming while confirming **5/5** 64-bit `.so` libraries (including `12.30 MiB` `libmesh_router.so`) pass 16KB ELF64 + ZIP alignment. |
| **6. Unrooted OEM QA** | `aib_apk_install`, `aib_run`, `aib_devices` | v3.5.0 adds `--user 0` (fixes vivo OriginOS `user 666`), install timeout + `fallback_push_download=True`, `sideloadable=True` builds, and live `assert_ui_contains` UI-tree assertions. |

---

## 3. Raw `AIBridge v3.5.0` `aib_apk_audit` Output (`v0.5.0` R8 Release APK)

```json
{
  "ok": true,
  "format": "apk",
  "size_bytes": 21291150,
  "size_mib": 20.3,
  "dex_count": 1,
  "abis": ["arm64-v8a"],
  "test_only": false,
  "debuggable": false,
  "sideloadable": true,
  "native_64bit_so_count": 5,
  "all_16kb_aligned": true,
  "finding_count": 0
}
```

---

## 4. Try AIBridge v3.5.0 on Your Own Android / Rust JNI Project

```bash
git clone https://github.com/liubendou/aibridge.git && cd aibridge && pip install -e .
claude mcp add aibridge -- aibridge-mcp

# Scaffold a 16KB-aligned Rust JNI + Jetpack Compose app in 1 call:
aibridge scaffold --name MyRustApp --package com.example.rustapp --out ./MyRustApp --with-rust-jni

# Or speed up & audit an existing project:
aibridge doctor --json
aibridge speedup ./YourApp --apply --json
aibridge audit ./YourApp --json
aibridge apk-audit ./YourApp/app/build/outputs/apk/release/app-release.apk --json
```

Repository: [**https://github.com/liubendou/aibridge**](https://github.com/liubendou/aibridge) (MIT License)
