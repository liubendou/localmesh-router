<div align="center">
  <h1>LocalMesh Router（中文说明）</h1>
  <p><strong>把一台免 Root 安卓手机变成 5GHz 软路由（Rust VLESS+XHTTP+REALITY）+ 离线局域网中枢（LocalMesh QUIC + MeshVerse）—— 全程基于 <a href="https://github.com/liubendou/aibridge">AIBridge MCP v3.4.0</a> 构建、提速、审计并真机验包，一次都没打开过 Android Studio。</strong></p>

  <p>
    <a href="README.md">English</a> ·
    <a href="docs/aibridge-case-study.md">AIBridge 实战拆解</a> ·
    <a href="benchmarks/README.md">实测数据与复现</a> ·
    <a href="https://github.com/liubendou/localmesh-router/releases">下载 APK</a>
  </p>
</div>

**LocalMesh Router** 是一个采用 **Rust JNI + Kotlin Jetpack Compose** 编写的开源 Android 一体化软路由与局域网应用，用于解决「无电脑常驻 5GHz 校园网/Wi-Fi 热点分流 + 离线高速局域网协作传文件」场景。该项目同时也是 [**AIBridge MCP v3.4.0 (`liubendou/aibridge`)**](https://github.com/liubendou/aibridge) 的真实端到端实战案例：在 **0 次启动 Android Studio、未解锁 Bootloader、未 Root Android 16 真机** 条件下，完成从脚手架搭建、Gradle 8 秒增量编译、24 项静态安全审计满分（100/100）到 16KB ELF64 原生 `.so` 验包的全链路交付，原生兼容 **Claude Code、Cursor、Codex 与 Antigravity**。

---

## 前后对比：不用 vs 用了 AIBridge MCP 开发本项目的真实效果

![AIBridge MCP 前后对比演示](./assets/aibridge-demo.gif)

| 研发环节 | 常规方式（手开 Android Studio + 零散 ADB） | 接入 [AIBridge MCP v3.4.0](https://github.com/liubendou/aibridge)（本项目 `v0.4.0` 实测） |
| :--- | :--- | :--- |
| **建工程与架构起手** | 手动启动 IDE（约 3GB 内存）、配 Gradle / Compose / Edge-to-Edge | **0 次启动 Android Studio**，`aib_project_scaffold` 1 次调用生成 AGP 9.0.1 + Compose M3 + UDF 工程 |
| **编译迭代速度** | 未调优构建慢，编译 / 装包 / 启动 / 拉日志要敲 4~5 条命令 | `aib_speedup` 调优后增量 `assembleDebug` 仅需 **8 秒**，日常靠 `aib_run` 1 次调用完成闭环 |
| **代码安全与 Compose 质量** | `usesCleartextTraffic`、生命周期泄漏、滥用 `GlobalScope` 往往后期才爆雷 | `aib_security_audit` 24 项静态扫描直出 **100 / 100（0 高危 / 0 中危 / 0 低危）** |
| **Google Play 16KB ELF64 验包** | 交叉编译 Rust `.so` 若漏配页对齐，上传商店才报错 | 纯 Python `aib_apk_audit`（免装 SDK）实测 **9/9 个 64 位 `.so` 全部 PASS**（含 12.3 MB `libmesh_router.so`） |
| **免 Root 真机排障** | 盲猜 OEM 省电断网和热点网卡 IP | `aib_devices(diagnose=True)` + `aib_screenshot` + `aib_logcat_tail` 在未 Root Android 16 真机直接验证 |

> 完整工具调用记录与排查细节见 [`docs/aibridge-case-study.md`](./docs/aibridge-case-study.md)。

---

## 最懒上手：直接让你的 AI 帮你装并跑一遍验收

把下面这句话复制发给 **Claude Code / Cursor / Codex / Antigravity**：

> 帮我安装并配置 `https://github.com/liubendou/aibridge` MCP，克隆 `https://github.com/liubendou/localmesh-router`，并运行 `./scripts/verify-all.sh --yes --with-apk --json` 完成 Rust/Android 编译与 16KB 验包。

或者手动一行命令安装：

```bash
# 安装对外 Agent Skill（接入 skills.sh 生态）
npx skills add liubendou/localmesh-router

# 安装并注册 AIBridge MCP（默认 studio 档 23 个纯 ADB 免 Root 工具）
pip install aibridge
claude mcp add aibridge -- aibridge-mcp
```

---

## 核心功能一览（单 `.so` 融合双引擎）

1. **纯 Rust 软路由分流引擎（`mini-reality-xhttp` + `mesh-router-ffi`）**
   - 监听 `:1080` 混合 SOCKS5/HTTP 代理，支持 `VLESS + XHTTP(stream-one) + HTTP/2 + XTLS-REALITY`、双隧道池轮询、20 秒 H2 `PING` 心跳断链自愈、IPv4 优先直连防校园网 IPv6 卡顿、SSRF 防护。
   - 默认 **`谷歌/TG 精选`（`foreign_apps`）** 模式：Google / YouTube / GitHub / AI / X / Discord 以及 Telegram 域名 + 全部 7 段官方 IPv4 CIDR 走代理，国内与内网全直连；另支持绕过大陆、全局、直连、可选去广告。
   - 动态 `/proxy.pac`（`:8088`）：纯正则与数值 IP 匹配，零 `isInNet`/`dnsResolve` 阻塞泄露，严格校验 `Host` 防 JS 注入。
   - 内置 HTTPS 订阅拉取与解析、校园网门户 30 秒保活探测、实时在线终端统计（绕开 Android 16 SELinux 对 `/proc/net/arp` 的封禁）。
2. **MeshVerse 离线局域网游乐场（`:7788` / `:7443`）+ LocalMesh QUIC（`:7777`）**
   - 集成 [`liubendou/localmesh`](https://github.com/liubendou/localmesh) QUIC TLS 1.3 + BLAKE3 断点续传与 1 对 N P2P 中继广播。
   - **零 CDN 局域网网页**：首屏超大一键隔空投送（收到文件自动通过 `MediaStore.Downloads` 导出到公开 `下载/LocalMesh`，免申请存储权限）、支持系统「分享 → LocalMesh Router」直接丢进投送墙、局域网实时聊天、多人同步画板、零 STUN 局域网 WebRTC 语音对讲、`🚀 Telegram 一键直连代理`（`tg://socks`）以及 `📲 零流量装本 App`（`/api/verse/app.apk`）。
   - **按子网精准应答的纯 Rust mDNS**：自动把 `mesh.local` / `lm.local` 解析为热点网卡 IP（优先 `wlan2` / `wlan1` / `ap*`），并每 5 秒自动扫描新开启的热点网卡加入组播组。

---

## 坦诚说明：免 Root 安卓热点的技术边界

本项目坚持实话实说、绝不夸大：
- 在**未 Root** 的 Android 手机上，系统 `netd` 会把热点转发（`wlan2 → wlan0`）留在内核态直通，既不经过普通 App，也**绕过本机自己的 `VpnService`（`tun0`）**；Termux、`proot`、Shizuku（`adb shell`）均无内核 `CAP_NET_ADMIN` 权限，同样无法透明劫持热点。
- 因此在免 Root 模式下：
  - **浏览器**通过 PAC（`:8088`）或代理（`:1080`）无缝分流；
  - **Telegram**在网页首屏点一下 `🚀 Telegram 一键直连代理` 即可直通；
  - 若需要**副机所有国外原生 App（YouTube / Play 商店 / X）零配置直通**，需要 **Root 透明劫持（如刷过 Magisk/KernelSU 的备用机挂 `iptables REDIRECT`）**，或后续版本加入的**副机客户端 `VpnService` 模式**。

---

## 30 秒本地构建与复现验证

```bash
git clone https://github.com/liubendou/localmesh-router.git
cd localmesh-router

# 1. 运行全部 21 个 Rust 单测 + 24 个 Android 单测
./scripts/verify-all.sh --yes --json

# 2. 交叉编译 16KB 对齐的 arm64-v8a libmesh_router.so 并打 APK
./scripts/build-android-rust.sh --yes --json
cd android && ./gradlew assembleDebug --no-daemon

# 3. 用 AIBridge 跑 24 项安全审计与 16KB ELF64 验包
aibridge audit . --json
aibridge apk-audit ./app/build/outputs/apk/debug/app-debug.apk --json
```

---

## 关联开源项目
- [**AIBridge (`liubendou/aibridge`)**](https://github.com/liubendou/aibridge) — 免 Root 优先的 Android 开发加速器与 MCP Server（v3.4.0），本项目全程核心工程工具链。
- [**LocalMesh (`liubendou/localmesh`)**](https://github.com/liubendou/localmesh) — 100% 离线零流量 QUIC 局域网传文件引擎（v0.1.0）。

## 开源协议
[MIT](./LICENSE) © 2026 liubendou
