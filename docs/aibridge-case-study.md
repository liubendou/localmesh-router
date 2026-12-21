# Case Study: Building & Auditing LocalMesh Router End-to-End with AIBridge MCP v3.4.0 (0 Android Studio Launches)

This document records the exact, reproducible engineering evidence of how [**AIBridge (`liubendou/aibridge` v3.4.0)**](https://github.com/liubendou/aibridge) powered the entire lifecycle of **LocalMesh Router (`v0.1.0` -> `v0.4.0`)** on a stock, locked-bootloader, **unrooted Android 16 phone** without opening Android Studio once.

---

## 1. The Challenge
Building a production-grade hybrid **Rust JNI + Kotlin Jetpack Compose** Android app typically triggers five major friction points for AI coding agents:
1. **Heavy IDE lock-in**: Bootstrapping AGP 9 + Kotlin 2.2 + Compose BOM + Material 3 + Edge-to-Edge correctly without Android Studio wizards.
2. **Slow inner loop**: Cold Gradle syncs and multi-step `gradlew` + `adb install` + `am start` + `logcat` + `screencap` ping-pong burning minutes and context tokens.
3. **Silent security & Compose regressions**: Cleartext flags, `GlobalScope`, un-immutable lists causing recomposition jank, or unsafe intent/file handling.
4. **Google Play API 35+ 16KB page-size mandate**: Cross-compiled Rust `.so` binaries silently default to 4KB alignment unless explicitly linked with `-Wl,-z,max-page-size=16384` and verified at both the ELF64 `PT_LOAD` and APK ZIP offset layers.
5. **Unrooted OEM real-device quirks**: Vendor battery killers, multi-user ADB errors (`user 666`), and hotspot interface classification (`wlan2` vs `wlan0`).

---

## 2. Exact AIBridge Tools Used & Measured Outcomes

| Phase | AIBridge Tool (`--profile studio`, unrooted) | Measured Result on `localmesh-router` |
| :--- | :--- | :--- |
| **1. Spec & Scaffold** | `android-indie-flow` skill + `aib_project_scaffold` | Generated clean AGP 9.0.1 / Gradle 9.2.0 / Kotlin 2.2.10 / Compose BOM 2025.12.01 / Edge-to-Edge project with UDF architecture in 1 call. |
| **2. Build Speedup** | `aib_speedup` | Configured parallel builds, Gradle caching, Kotlin caching, non-transitive R classes, and tuned JVM heap — incremental `assembleDebug` finished in **8 seconds**. |
| **3. Static Security & Perf Gate** | `aib_security_audit` (24-point check) | Audited Compose stability (`@Immutable`, `ImmutableList`), lifecycle collection (`collectAsStateWithLifecycle`), cleartext policy, and secret hygiene -> **100 / 100 (`0 CRITICAL`, `0 HIGH`, `0 MEDIUM`, `0 LOW`)**. |
| **4. 16KB ELF64 + ZIP Binary Verification** | `aib_apk_audit` (pure Python, zero SDK needed) | Audited all **9 64-bit `.so` binaries** inside the 54.0 MiB APK, including our custom **12.3 MiB Rust JNI `libmesh_router.so`**: `elf_min_p_align = 16384`, `zip_16k_ok = true`, `all_16kb_aligned = true`, `finding_count = 0`. |
| **5. Real Unrooted Android 16 QA** | `aib_devices(diagnose=True)`, `aib_screenshot`, `aib_logcat_tail` | Verified live UI rendering, 4-tab layout, hotspot detection, and live proxy + MeshVerse endpoints on stock unrooted Android 16 hardware. |

---

## 3. Sample Raw `aib_apk_audit` Output (v0.4.0)

```json
{
  "ok": true,
  "format": "apk",
  "size_mib": 54.0,
  "dex_count": 10,
  "native_64bit_so_count": 9,
  "all_16kb_aligned": true,
  "finding_count": 0,
  "native_64bit_libs_sample": {
    "entry": "lib/arm64-v8a/libmesh_router.so",
    "size_bytes": 12901736,
    "compressed": false,
    "elf_min_p_align": 16384,
    "elf_16k_ok": true,
    "zip_16k_ok": true
  }
}
```

---

## 4. Try AIBridge on Your Own Android Project

```bash
pip install aibridge
claude mcp add aibridge -- aibridge-mcp

# Run on any existing Android repo (no root required):
aibridge doctor --json
aibridge speedup ./YourApp --apply --json
aibridge audit ./YourApp --json
aibridge apk-audit ./YourApp/app/build/outputs/apk/debug/app-debug.apk --json
```

Repository: [**https://github.com/liubendou/aibridge**](https://github.com/liubendou/aibridge) (MIT License)
