# Benchmarks & Reproducible Verification (v0.5.0)

Every number cited in `README.md` comes from real commands executed on the **same Linux x86_64 host (JDK 21)** + an **unrooted Android 16 phone (`arm64-v8a`)** using [**AIBridge MCP v3.5.0**](https://github.com/liubendou/aibridge).

## 1. Same-Machine Before vs. After Gradle Build Speedup (`aib_speedup`)

| Configuration | Command | Measured Time | Speedup |
| :--- | :--- | :---: | :---: |
| **Before (Cold Unoptimized)** | `./gradlew clean assembleDebug --no-daemon --no-build-cache --no-parallel --no-configuration-cache` | **`30.27s`** | 1.0× |
| **After (`aib_speedup` Warm Parallel + Cache)** | `./gradlew assembleDebug` (tuned `gradle.properties`) | **`6.88s`** | **4.4×** |
| **After (`aib_speedup` Cached Clean Build)** | `./gradlew clean assembleDebug` (with Gradle build cache) | **`2.59s`** | **11.7×** |
| **After (Incremental Up-to-Date)** | `./gradlew assembleDebug` | **`0.81s`** | **37.4×** |

## 2. APK Size & Binary Audit (`AIBridge v3.5.0` `aib_apk_audit`)

| Artifact | Size | DEX Count | Native `.so` | `test_only` / `sideloadable` | 16KB ELF64 + ZIP |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **v0.4.0 Multi-ABI Debug (Before)** | `54.00 MiB` (`56,623,046 B`) | 10 | 9 (`14.71 MiB` non-arm64 bloat) | `false` / `true` | 9/9 PASS |
| **v0.5.0 `arm64-v8a` Debug** | `39.19 MiB` (`41,089,929 B`, **−27.4%**) | 10 | 5 (`arm64-v8a` only) | `false` / `true` | 5/5 PASS |
| **v0.5.0 `arm64-v8a` R8 Release (After)** | **`20.30 MiB`** (`21,291,150 B`, **−62.4%**) | **1** | **5 (`arm64-v8a` only)** | **`false` / `true` (`debuggable=false`)** | **5/5 PASS (0 findings)** |

## 3. Automated Tests, Security Audit & Live Device Probes

| Metric | Measured Result | Verification Command |
| :--- | :--- | :--- |
| **Rust Engine Tests** | **21 / 21 PASS** (`1s`, 0 warnings) | `cargo test --workspace` |
| **Rust `arm64-v8a` Release `.so`** | **`12.30 MiB`** (`12,901,400 B`, `11s`, 14 JNI symbols, 16KB aligned) | `./scripts/build-android-rust.sh --yes --json` |
| **Android Kotlin Unit Tests** | **24 / 24 PASS** (`11s`, 0 warnings) | `cd android && ./gradlew testDebugUnitTest --no-daemon` |
| **AIBridge 24-Point Security Audit** | **100 / 100** (`0 CRITICAL / 0 HIGH / 0 MEDIUM / 0 LOW`) | `aibridge audit ./android --json` |
| **AIBridge v3.5.0 AXML + 16KB Audit** | **PASS (`0 findings`)**, `test_only=false`, `sideloadable=true`, `all_16kb_aligned=true` | `aibridge apk-audit <apk> --json` |
| **Unrooted Android 16 Live Traffic** | Google HTTP 204 **`580ms`**, Telegram HTTP 302 **`1.38s`**, Direct domestic **`46ms`**, Hotspot LAN RTT **`10.7ms`** (0% loss) | `curl -x socks5h://127.0.0.1:1080` + LAN ping |
| **Android Studio IDE Launches** | **0** | 100% CLI + `aibridge-mcp --profile studio` |

## 4. Reproduce Locally

```bash
chmod +x scripts/build-android-rust.sh scripts/verify-all.sh benchmarks/run_local_bench.sh
./benchmarks/run_local_bench.sh --yes --json
./scripts/verify-all.sh --yes --with-apk --json
```
