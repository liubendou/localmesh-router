<div align="center">
  <h1>LocalMesh Router</h1>
  <p><strong>Turn an unrooted Android phone into a 5GHz soft-router (Rust VLESS+XHTTP+REALITY) + offline LocalMesh QUIC &amp; MeshVerse LAN hub — built, slimmed (−62.4%), &amp; audited end-to-end with <a href="https://github.com/liubendou/aibridge">AIBridge MCP v3.5.0</a> without opening Android Studio.</strong></p>

  <p>
    <a href="https://github.com/liubendou/localmesh-router/releases"><img src="https://img.shields.io/github/v/release/liubendou/localmesh-router" alt="Release"></a>
    <a href="LICENSE"><img src="https://img.shields.io/github/license/liubendou/localmesh-router" alt="License"></a>
    <a href="https://github.com/liubendou/localmesh-router/actions"><img src="https://img.shields.io/badge/tests-45%2F45%20pass-10b981" alt="45/45 Tests"></a>
    <a href="docs/aibridge-case-study.md"><img src="https://img.shields.io/badge/AIBridge%20Audit-100%2F100-38bdf8" alt="AIBridge Security Audit 100/100"></a>
    <a href="benchmarks/README.md"><img src="https://img.shields.io/badge/Release%20APK-20.3%20MiB%20·%2016KB%20PASS-10b981" alt="20.3 MiB 16KB PASS"></a>
    <a href="README.zh-CN.md">简体中文</a>
  </p>
</div>

**LocalMesh Router** is an open-source Rust JNI and Android Jetpack Compose application built for turning an unrooted Android phone (with hardware 5GHz STA+AP concurrency) into a persistent split-routing soft-router (`VLESS + XHTTP(stream-one) + HTTP/2 + XTLS-REALITY`) and an offline zero-CDN local intranet (`MeshVerse` + [`LocalMesh`](https://github.com/liubendou/localmesh) QUIC file transfer). Built, optimized (`30.27s` → `6.88s` Gradle builds, `54.00 MiB` → `20.30 MiB` R8 Release APK), and audited (`100/100` static score, `5/5` 16KB ELF64 + AXML `test_only=false` verification) on a stock unrooted Android 16 phone using [**AIBridge MCP v3.5.0 (`liubendou/aibridge`)**](https://github.com/liubendou/aibridge), natively compatible with **Claude Code, Cursor, Codex, and Antigravity**.

## Before / After: Same-Machine Measured Results with AIBridge MCP v3.5.0

![Real measured Before vs After results and Android 16 UI](./assets/aibridge-demo.gif)

| Stage | Before (Unoptimized / Manual) | After with [AIBridge MCP v3.5.0](https://github.com/liubendou/aibridge) (Same Machine, `v0.5.0`) |
| :--- | :--- | :--- |
| **Gradle Build Time (JDK 21)** | **`30.27s`** (`clean assembleDebug --no-daemon --no-build-cache --no-parallel`) | **`6.88s`** warm (**4.4×**), **`2.59s`** cached clean (**11.7×**), **`0.81s`** incremental (**37.4×**) via `aib_speedup` |
| **APK Size & DEX Bloat** | **`54.00 MiB`** (`10 DEX`, `14.71 MiB` unused `x86_64`/`armeabi-v7a` bloat) | **`20.30 MiB`** (**−62.4%**), **`1 DEX`**, `arm64-v8a` + R8 guided by `aib_apk_audit` `APK-06` |
| **Security & Compose Audit** | Manual Lint / late review surprises | **`100 / 100`** on 24-point `aib_security_audit` (`0 CRITICAL · 0 HIGH · 0 MEDIUM · 0 LOW`) |
| **AXML `testOnly` & 16KB ELF64** | `android:testOnly="true"` & 4KB `.so` missed until install/Play rejection | **`5 / 5` 16KB ELF64 + ZIP PASS**, `test_only=false`, `sideloadable=true` via pure-Python `aib_apk_audit` |
| **IDE & Device Verification** | Heavy Android Studio (~3 GB RAM) + separate `adb` commands | **0 Android Studio launches**, `45/45` tests (`21` Rust + `24` Kotlin), CI green on unrooted Android 16 |

> Full command logs, raw JSON audit outputs, and reproduction scripts live in [`docs/aibridge-case-study.md`](./docs/aibridge-case-study.md) and [`benchmarks/README.md`](./benchmarks/README.md).

---

## Fastest Setup: Ask Your AI Agent to Install & Verify

Paste this single prompt into **Claude Code, Cursor, Codex, or Antigravity**:

> Install AIBridge MCP v3.5.0 from `https://github.com/liubendou/aibridge`, clone `https://github.com/liubendou/localmesh-router`, and run `./scripts/verify-all.sh --yes --with-apk --json` to build and audit the 16KB-aligned APK.

Or run directly in your terminal:

```bash
# 1. Install the companion Agent Skill (for Claude Code / Cursor / Codex / Antigravity)
npx skills add liubendou/localmesh-router

# 2. Install AIBridge MCP v3.5.0 (23 unrooted-safe Android tools, zero root needed)
git clone https://github.com/liubendou/aibridge.git && pip install -e ./aibridge
claude mcp add aibridge -- aibridge-mcp
```

---

## Architecture (Inside One `12.30 MiB` 16KB-Aligned `libmesh_router.so`)

```text
Upstream 5GHz Wi-Fi (wlan0) ◄──► Android Phone (Unrooted, STA+AP Concurrency) ◄──► Hotspot Clients (wlan2 / USB-C)
                                  ├─ :1080  Mixed SOCKS5/HTTP Proxy (2-tunnel VLESS+XHTTP+H2+REALITY pool)
                                  ├─ :8088  Dynamic /proxy.pac (pure regex/numeric, zero blocking DNS calls)
                                  ├─ :5353  Subnet-aware mDNS Responder (mesh.local & lm.local -> wlan2 first)
                                  ├─ :7777  LocalMesh QUIC TLS 1.3 + BLAKE3 multi-stream transfer (from liubendou/localmesh)
                                  ├─ :7788  MeshVerse Offline Mini-Internet (Zero-CDN: 1-tap drop, chat, canvas, tg://socks, APK share)
                                  └─ :7443  Self-signed HTTPS mirror (wss:// + zero-STUN LAN WebRTC voice)
```

### Key Capabilities (`v0.5.0`)
- **Pure-Rust Split-Routing Soft-Router (`mini-reality-xhttp` + `mesh-router-ffi`)**:
  - Unlocked mobile throughput: `16 KiB` TLS records, `4 MiB` H2 stream window, `16 MiB` connection window, 2-tunnel round-robin pool, `20s` H2 `PING` heartbeat with `10s` zombie recovery, and IPv4-first `connect_direct()` (`3s` timeout).
  - Smart split routing: `foreign_apps` default (Google, YouTube, GitHub, AI tools, X, Discord, plus Telegram domains and all 7 official Telegram IPv4 CIDRs -> `PROXY`; domestic & LAN -> `DIRECT`), plus `bypass_cn`, `global`, `direct`, optional adblock, and SSRF guard.
  - HTTPS Base64/plain subscription importer and Captive Portal keep-alive probe (`30s` socket check).
- **MeshVerse Offline LAN Playground (`:7788` / `:7443`) + LocalMesh QUIC (`:7777`)**:
  - Screen-1 1-tap photo/file drop zone, auto-exported into public `Downloads/LocalMesh` via `MediaStore.Downloads` (zero storage permissions on Android 10–16), plus Android Share Sheet (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) direct drop.
  - Real-time WebSocket LAN chat, BLAKE3-verified airdrop wall, live collaborative whiteboard, zero-STUN LAN WebRTC voice (`iceServers: []`), 1-tap `tg://socks` Telegram proxy button, and zero-data APK sharing (`GET /api/verse/app.apk`).
  - Subnet-aware mDNS (`mesh.local` / `lm.local`) prioritizing hotspot interfaces (`wlan2` / `wlan1` / `ap*`) and live tracking of active WebSocket + recent proxy clients.
- **Lean `arm64-v8a` R8 Release Build**: Stripped unused emulator ABIs (`−14.71 MiB`), verified ProGuard JNI keep rules, compressed from `10 DEX` to **`1 DEX`** (`20.30 MiB` signed 16KB-aligned APK).

---

## 30-Second Minimal Build & Verification

```bash
# Run all 21 Rust tests + 24 Android unit tests
git clone https://github.com/liubendou/localmesh-router.git
cd localmesh-router
./benchmarks/run_local_bench.sh --yes --json

# Cross-compile 16KB-aligned libmesh_router.so (auto-detects ANDROID_NDK_HOME) + assemble R8 Release APK
./scripts/build-android-rust.sh --yes --json
cd android && ./gradlew testDebugUnitTest assembleRelease --no-daemon

# Audit security (24 rules) + AXML testOnly + 16KB ELF64 alignment with AIBridge v3.5.0
aibridge audit . --json
aibridge apk-audit ./app/build/outputs/apk/release/app-release-unsigned.apk --json
```

> Want to skip compiling? Download the `20.30 MiB` 16KB-aligned `arm64-v8a` Release APK directly from [GitHub Releases](https://github.com/liubendou/localmesh-router/releases).

---

## Benchmarks & Honest Comparisons

> All measurements are reproducible via [`benchmarks/README.md`](./benchmarks/README.md) and [`benchmarks/run_local_bench.sh`](./benchmarks/run_local_bench.sh).

### 1. LocalMesh Router vs. Mainstream Alternatives

| Dimension | **LocalMesh Router (`v0.5.0`)** | ClashMeta / v2rayNG | LocalSend | OpenWrt Travel Router |
| :--- | :---: | :---: | :---: | :---: |
| **Soft-Router + Offline LAN Hub in 1 App** | **Yes (`20.3 MiB`, Proxy + QUIC + MeshVerse)** | Proxy only | File transfer only | Needs custom packages |
| **Hardware Cost** | **$0 (existing Android phone)** | $0 | $0 | $35–$90 dedicated box |
| **Root Required** | **No (unrooted Android 8–16)** | No (phone-local VPN) | No | N/A (full Linux root) |
| **Transparent Hotspot Hijack (Zero Client Config)** | **No** (OS `netd` boundary on unrooted Android) | No (unrooted hotspot bypasses `tun0`) | N/A | **Yes (`iptables`/`nftables`)** |
| **Zero-CDN Browser Intranet (Chat / Drop / Voice)** | **Yes (`:7788` / `:7443`)** | No | No | Manual setup |
| **Measured Live Latency (Unrooted Android 16)** | **580ms Google / 46ms Direct / 10.7ms LAN** | Comparable proxy speed | LAN only | Comparable |

**Honest Selection Advice**:
- Choose an **OpenWrt travel router** (or a **rooted Android phone** with `iptables REDIRECT/TPROXY`) if you require zero-configuration transparent proxying for every native app on connected phones.
- Choose **LocalMesh Router** if you want a **$0, zero-root** Android phone to simultaneously run a split-routing `VLESS+XHTTP+REALITY` gateway (PAC + `tg://socks`) and an instant offline `MeshVerse` + `LocalMesh` QUIC intranet.

### 2. Why We Built This With AIBridge MCP v3.5.0 (vs. Other Android AI Tools)

| Dimension | **[AIBridge MCP v3.5.0](https://github.com/liubendou/aibridge)** | `mcp-android-emulator` | `mobile-mcp` | Manual Android Studio |
| :--- | :---: | :---: | :---: | :---: |
| **Unrooted Physical Phone First (Android 8–16)** | **Yes (23 studio tools + OEM `--user 0` & timeout fallback)** | Emulator-focused | Yes (Android + iOS) | Yes (heavy GUI) |
| **1-Call Build + Install + Launch + UI Assert Loop** | **Yes (`aib_run` with `sideloadable` & `assert_ui_contains`)** | Separate calls | UI automation only | Manual clicks |
| **Gradle Build Optimizer (`aib_speedup`)** | **Yes (`30.27s → 6.88s`, `2.59s` cached clean)** | No | No | Manual tuning |
| **24-Point Static Security & Compose Audit** | **Yes (scored `100/100` here)** | No | No | Manual Lint setup |
| **Pure-Python AXML `testOnly` + ABI Bloat + 16KB Verifier** | **Yes (`5/5` `.so` PASS, guided `54 → 20.3 MiB` slim)** | No | No | Requires SDK / `readelf` |
| **Rust JNI 16KB Scaffold & NDK Doctor** | **Yes (`--with-rust-jni` + `native_jni` check)** | No | No | Manual setup |
| **iOS Simulator / Cross-Platform UI Driving** | Android / KMP / Flutter focus | Android only | **Yes (iOS + Android)** | Android only |

**Honest Selection Advice**:
- Use **`mobile-mcp`** when your primary workflow is cross-platform iOS + Android UI automation.
- Use **[AIBridge MCP v3.5.0](https://github.com/liubendou/aibridge)** when building, speeding up, auditing, and verifying real **Android / Kotlin / Compose / Rust JNI** apps on unrooted phones from Claude Code, Cursor, Codex, or Antigravity without touching Android Studio.

---

## Frequently Asked Questions

### 1. Why can't an unrooted Android phone transparently hijack hotspot traffic?
Android's `netd` routes tethering interfaces (`wlan2 -> wlan0`) directly in the Linux kernel `FORWARD` / NAT path, bypassing both user-space sockets and the host's own `VpnService` (`tun0`). Neither Termux, `proot`, nor Shizuku (`adb shell`, `uid=2000`) holds `CAP_NET_ADMIN` to alter kernel `iptables`/`ip rule` tables. On unrooted Android, downstream devices opt in explicitly via PAC (`:8088`), SOCKS5/HTTP (`:1080`), or the 1-tap `tg://socks` button on `:7788`. Rooted Android devices (e.g., Magisk/KernelSU) can add `iptables -t nat PREROUTING -j REDIRECT` + `SO_ORIGINAL_DST` on top of the exact same Rust engine.

### 2. How did you shrink the APK from 54.0 MiB to 20.3 MiB while keeping 16KB alignment?
AIBridge v3.5.0's `aib_apk_audit` flagged `14.71 MiB` of unused `x86_64`/`armeabi-v7a` `.so` bloat alongside our `arm64-v8a` Rust library. Filtering `ndk { abiFilters += listOf("arm64-v8a") }`, configuring `proguard-rules.pro` for JNI `MeshRouterBridge`, and enabling R8 + resource shrinking cut the APK by **62.4%** (`54.00 MiB → 20.30 MiB`, `10 DEX → 1 DEX`) while keeping all 5 64-bit `.so` libraries 16KB ELF64 + ZIP aligned (`test_only=false`, `sideloadable=true`).

### 3. Does this repo work with Claude Code, Cursor, Codex, and Antigravity?
Yes. Install the repository skill with `npx skills add liubendou/localmesh-router`, register AIBridge via `claude mcp add aibridge -- aibridge-mcp`, and point your agent to [`AGENTS.md`](./AGENTS.md) and [`scripts/verify-all.sh`](./scripts/verify-all.sh) (`--yes --json`).

---

## Related Projects by [@liubendou](https://github.com/liubendou)
- [**AIBridge (`liubendou/aibridge` v3.5.0)**](https://github.com/liubendou/aibridge) — Unrooted-first Android dev accelerator & MCP server that built, slimmed, and audited this entire app.
- [**LocalMesh (`liubendou/localmesh` v0.1.0)**](https://github.com/liubendou/localmesh) — 100% offline, zero-cellular-data QUIC mesh file transfer engine embedded inside this router.

## License
[MIT](./LICENSE) © 2026 liubendou
