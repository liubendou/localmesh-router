pub mod config;
pub mod mdns;
pub mod meshverse;
pub mod pac;
pub mod portal;
pub mod proxy;
pub mod router_rules;

#[cfg(target_os = "android")]
mod jni_bridge;

use anyhow::{anyhow, Result};
use config::{
    parse_port_from_listen, ConnectedClientInfo, RouterConfigJson, RouterStats,
    RouterStatusSnapshot, PROXY_CLIENT_TTL,
};
use mdns::{ordered_lan_ips, MdnsResponder};
use mesh_core::{MeshNode, NodeConfig};
use meshverse::{
    build_unified_router, set_app_apk_path, try_start_https_mirror, VerseState, DEFAULT_HTTPS_PORT,
};
use pac::PacServer;
use proxy::ProxyServer;
use router_rules::RuleEngine;
use serde::Serialize;
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;
use tokio::runtime::Runtime;
use tokio::sync::oneshot;
use tokio::task::JoinHandle;

struct MeshInstance {
    node: Arc<MeshNode>,
    web_port: u16,
    verse: Option<Arc<VerseState>>,
    web_shutdown: Option<oneshot::Sender<()>>,
    web_task: Option<JoinHandle<()>>,
    https_shutdown: Option<oneshot::Sender<()>>,
    https_task: Option<JoinHandle<()>>,
    mdns: Option<MdnsResponder>,
}

struct RouterInstance {
    proxy: Option<ProxyServer>,
    pac: Option<PacServer>,
    proxy_listen_configured: String,
    pac_listen_configured: String,
    stats: Arc<RouterStats>,
}

static RUNTIME: OnceLock<Runtime> = OnceLock::new();
static MESH_SLOT: OnceLock<Mutex<Option<MeshInstance>>> = OnceLock::new();
static ROUTER_SLOT: OnceLock<Mutex<RouterInstance>> = OnceLock::new();

fn runtime() -> &'static Runtime {
    RUNTIME.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .build()
            .expect("failed to initialize Tokio runtime for mesh-router-ffi")
    })
}

fn mesh_slot() -> &'static Mutex<Option<MeshInstance>> {
    MESH_SLOT.get_or_init(|| Mutex::new(None))
}

fn router_slot() -> &'static Mutex<RouterInstance> {
    ROUTER_SLOT.get_or_init(|| {
        Mutex::new(RouterInstance {
            proxy: None,
            pac: None,
            proxy_listen_configured: config::DEFAULT_PROXY_LISTEN.to_string(),
            pac_listen_configured: config::DEFAULT_PAC_LISTEN.to_string(),
            stats: RouterStats::new(),
        })
    })
}

#[derive(Serialize)]
struct FfiResponse<T: Serialize> {
    ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    data: Option<T>,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<String>,
}

fn ok_json<T: Serialize>(data: T) -> String {
    serde_json::to_string(&FfiResponse {
        ok: true,
        data: Some(data),
        error: None,
    })
    .unwrap_or_else(|e| format!(r#"{{"ok":false,"error":"serialize error: {e}"}}"#))
}

fn err_json(err: impl ToString) -> String {
    serde_json::to_string(&FfiResponse::<serde_json::Value> {
        ok: false,
        data: None,
        error: Some(err.to_string()),
    })
    .unwrap_or_else(|_| r#"{"ok":false,"error":"unknown error"}"#.to_string())
}

fn active_mesh() -> Result<(Arc<MeshNode>, u16)> {
    let guard = mesh_slot().lock().map_err(|_| anyhow!("mesh lock poisoned"))?;
    let inst = guard
        .as_ref()
        .ok_or_else(|| anyhow!("LocalMesh node is not running"))?;
    Ok((Arc::clone(&inst.node), inst.web_port))
}

async fn shutdown_mesh_instance(mut inst: MeshInstance) {
    if let Some(mut mdns) = inst.mdns.take() {
        mdns.stop();
    }
    inst.node.shutdown();
    if let Some(tx) = inst.https_shutdown.take() {
        let _ = tx.send(());
    }
    if let Some(handle) = inst.https_task.take() {
        let abort_handle = handle.abort_handle();
        if tokio::time::timeout(Duration::from_secs(2), handle)
            .await
            .is_err()
        {
            abort_handle.abort();
        }
    }
    if let Some(tx) = inst.web_shutdown.take() {
        let _ = tx.send(());
    }
    if let Some(handle) = inst.web_task.take() {
        let abort_handle = handle.abort_handle();
        if tokio::time::timeout(Duration::from_secs(3), handle)
            .await
            .is_err()
        {
            abort_handle.abort();
        }
    }
}

fn build_mesh_info_value(node: &MeshNode, web_port: u16) -> serde_json::Value {
    let (pairing_code, pairing_ttl_secs) = node.pairing.current_code();
    let quic_port = node
        .local_addr()
        .map(|a| a.port())
        .unwrap_or(node.config.quic_port);
    let lan_ips = ordered_lan_ips();
    serde_json::json!({
        "running": true,
        "device_id": node.identity.device_id,
        "short_id": node.identity.short_id(),
        "device_name": node.identity.device_name,
        "platform": node.identity.platform,
        "quic_port": quic_port,
        "web_port": web_port,
        "pairing_code": pairing_code,
        "pairing_ttl_secs": pairing_ttl_secs,
        "lan_ips": lan_ips,
    })
}

fn stopped_mesh_info_value() -> serde_json::Value {
    let lan_ips = ordered_lan_ips();
    serde_json::json!({
        "running": false,
        "device_id": "",
        "short_id": "",
        "device_name": "",
        "platform": std::env::consts::OS,
        "quic_port": 0,
        "web_port": 0,
        "pairing_code": "",
        "pairing_ttl_secs": 0,
        "lan_ips": lan_ips,
    })
}

fn snapshot_router(inst: &RouterInstance) -> RouterStatusSnapshot {
    let proxy_listen = inst
        .proxy
        .as_ref()
        .map(|p| p.listen_addr().to_string())
        .unwrap_or_else(|| inst.proxy_listen_configured.clone());
    let pac_listen = inst
        .pac
        .as_ref()
        .map(|p| p.listen_addr().to_string())
        .unwrap_or_else(|| inst.pac_listen_configured.clone());
    let node_server = inst
        .proxy
        .as_ref()
        .map(|p| p.node_server())
        .unwrap_or_default();

    let mut connected_clients = Vec::new();
    for ip in inst.stats.recent_proxy_clients(PROXY_CLIENT_TTL) {
        connected_clients.push(ConnectedClientInfo {
            label: format!("代理终端 {ip}"),
            ip,
            source: "proxy".to_string(),
        });
    }

    let mut verse_online_count = 0usize;
    if let Ok(mesh_guard) = mesh_slot().lock() {
        if let Some(ref mesh_inst) = *mesh_guard {
            if let Some(ref verse) = mesh_inst.verse {
                let clients = verse.online_clients();
                verse_online_count = clients.len();
                for (nick, ip) in clients {
                    connected_clients.push(ConnectedClientInfo {
                        ip,
                        source: "web".to_string(),
                        label: nick,
                    });
                }
            }
        }
    }

    RouterStatusSnapshot {
        proxy_running: inst.proxy.is_some(),
        pac_running: inst.pac.is_some(),
        proxy_listen,
        pac_listen,
        node_configured: !node_server.is_empty(),
        node_server,
        active_connections: inst.stats.active_connections.load(std::sync::atomic::Ordering::Relaxed),
        total_connections: inst.stats.total_connections.load(std::sync::atomic::Ordering::Relaxed),
        bytes_up: inst.stats.bytes_up.load(std::sync::atomic::Ordering::Relaxed),
        bytes_down: inst.stats.bytes_down.load(std::sync::atomic::Ordering::Relaxed),
        last_error: inst.stats.last_error(),
        recent_logs: inst.stats.recent_logs(),
        connected_clients,
        verse_online_count,
    }
}

/// High-level unified facade backing all 14 locked JNI methods and host unit tests.
pub struct RouterBridge;

impl RouterBridge {
    #[allow(clippy::too_many_arguments)]
    pub fn start_mesh_with_options(
        device_name: &str,
        data_dir: &str,
        receive_dir: &str,
        share_dir: &str,
        quic_port: u16,
        discovery_port: u16,
        web_port: u16,
        enable_discovery: bool,
        enable_web: bool,
    ) -> String {
        let mut cfg = NodeConfig::new(
            device_name.to_string(),
            PathBuf::from(data_dir),
            PathBuf::from(receive_dir),
        );
        cfg.share_dir = (!share_dir.trim().is_empty()).then(|| PathBuf::from(share_dir.trim()));
        cfg.quic_port = quic_port;
        cfg.discovery_port = discovery_port;
        cfg.web_port = web_port;
        cfg.enable_discovery = enable_discovery;

        let res: Result<serde_json::Value> = runtime().block_on(async {
            // Gracefully stop any previously running instance (and release its WebUI port) first.
            let prev = mesh_slot()
                .lock()
                .map_err(|_| anyhow!("mesh lock poisoned"))?
                .take();
            if let Some(old) = prev {
                shutdown_mesh_instance(old).await;
            }

            let node = MeshNode::start(cfg).await?;

            let (actual_web_port, verse_opt, web_shutdown, web_task, https_shutdown, https_task) =
                if enable_web {
                    let bind_addr =
                        SocketAddr::V4(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, web_port));
                    let listener = match tokio::net::TcpListener::bind(bind_addr).await {
                        Ok(l) => l,
                        Err(e) => {
                            node.shutdown();
                            return Err(anyhow!("failed to bind WebUI on {bind_addr}: {e}"));
                        }
                    };
                    let port = listener.local_addr()?.port();
                    // Start optional self-signed HTTPS mirror (for LAN WebRTC mic unlock).
                    let target_https_port = if enable_discovery {
                        DEFAULT_HTTPS_PORT
                    } else {
                        0
                    };
                    let verse_state = VerseState::new(
                        &node.config.receive_dir,
                        port,
                        target_https_port,
                    );
                    let app = build_unified_router(Arc::clone(&node), Arc::clone(&verse_state));

                    let (h_tx, h_task) = if enable_discovery {
                        match try_start_https_mirror(app.clone(), target_https_port).await {
                            Some((_hp, tx, task)) => (Some(tx), Some(task)),
                            None => (None, None),
                        }
                    } else {
                        (None, None)
                    };

                    let (tx, rx) = oneshot::channel::<()>();
                    let handle = tokio::spawn(async move {
                        let server = axum::serve(
                            listener,
                            app.into_make_service_with_connect_info::<SocketAddr>(),
                        )
                        .with_graceful_shutdown(async move {
                            let _ = rx.await;
                        });
                        if let Err(e) = server.await {
                            tracing::error!("embedded WebUI server error: {e}");
                        }
                    });
                    (port, Some(verse_state), Some(tx), Some(handle), h_tx, h_task)
                } else {
                    (0, None, None, None, None, None)
                };

            let mdns = if enable_discovery {
                MdnsResponder::try_start()
            } else {
                None
            };

            let info = build_mesh_info_value(&node, actual_web_port);
            let mut slot = mesh_slot()
                .lock()
                .map_err(|_| anyhow!("mesh lock poisoned"))?;
            *slot = Some(MeshInstance {
                node,
                web_port: actual_web_port,
                verse: verse_opt,
                web_shutdown,
                web_task,
                https_shutdown,
                https_task,
                mdns,
            });
            Ok(info)
        });

        match res {
            Ok(v) => ok_json(v),
            Err(e) => err_json(e),
        }
    }

    pub fn start_mesh(
        device_name: &str,
        data_dir: &str,
        receive_dir: &str,
        share_dir: &str,
        quic_port: u16,
        discovery_port: u16,
        web_port: u16,
    ) -> String {
        Self::start_mesh_with_options(
            device_name,
            data_dir,
            receive_dir,
            share_dir,
            quic_port,
            discovery_port,
            web_port,
            true,
            web_port > 0,
        )
    }

    pub fn stop_mesh() -> String {
        let prev = match mesh_slot().lock() {
            Ok(mut guard) => guard.take(),
            Err(_) => return err_json("mesh lock poisoned"),
        };
        if let Some(inst) = prev {
            runtime().block_on(shutdown_mesh_instance(inst));
        }
        ok_json(serde_json::json!({ "stopped": true }))
    }

    pub fn get_mesh_info() -> String {
        match mesh_slot().lock() {
            Ok(guard) => match guard.as_ref() {
                Some(inst) => ok_json(build_mesh_info_value(&inst.node, inst.web_port)),
                None => ok_json(stopped_mesh_info_value()),
            },
            Err(_) => err_json("mesh lock poisoned"),
        }
    }

    pub fn rotate_pairing_code() -> String {
        match active_mesh() {
            Ok((node, _)) => {
                let code = node.pairing.rotate(Duration::from_secs(300));
                ok_json(serde_json::json!({ "pairing_code": code }))
            }
            Err(e) => err_json(e),
        }
    }

    pub fn get_mesh_peers() -> String {
        match active_mesh() {
            Ok((node, _)) => ok_json(serde_json::json!({
                "discovered": node.discovered_peers(),
                "trusted": node.trusted_peers(),
            })),
            Err(e) => err_json(e),
        }
    }

    pub fn get_mesh_events() -> String {
        match active_mesh() {
            Ok((node, _)) => ok_json(serde_json::json!({
                "events": node.recent_events(),
            })),
            Err(e) => err_json(e),
        }
    }

    pub fn pair_with(addr: &str, code: &str) -> String {
        let res = (|| -> Result<serde_json::Value> {
            let (node, _) = active_mesh()?;
            let sock: SocketAddr = addr.trim().parse()?;
            let paired = runtime().block_on(node.pair_with(sock, code))?;
            Ok(serde_json::to_value(paired)?)
        })();
        match res {
            Ok(v) => ok_json(v),
            Err(e) => err_json(e),
        }
    }

    pub fn send_path(addr: &str, path: &str) -> String {
        let res = (|| -> Result<serde_json::Value> {
            let (node, _) = active_mesh()?;
            let sock: SocketAddr = addr.trim().parse()?;
            let summaries = runtime().block_on(node.send_path(sock, &PathBuf::from(path)))?;
            Ok(serde_json::to_value(summaries)?)
        })();
        match res {
            Ok(v) => ok_json(v),
            Err(e) => err_json(e),
        }
    }

    pub fn broadcast_path(addrs_csv: &str, path: &str) -> String {
        let res = (|| -> Result<serde_json::Value> {
            let (node, _) = active_mesh()?;
            let mut addrs = Vec::new();
            for item in addrs_csv.split(',').map(str::trim).filter(|s| !s.is_empty()) {
                addrs.push(item.parse::<SocketAddr>()?);
            }
            let report = runtime().block_on(node.broadcast_path(&addrs, &PathBuf::from(path)))?;
            Ok(serde_json::to_value(report)?)
        })();
        match res {
            Ok(v) => ok_json(v),
            Err(e) => err_json(e),
        }
    }

    pub fn start_router(config_json: &str) -> String {
        let res = (|| -> Result<RouterStatusSnapshot> {
            let cfg: RouterConfigJson = serde_json::from_str(config_json)
                .map_err(|e| anyhow!("invalid router config JSON: {e}"))?;
            let proxy_listen = cfg.effective_proxy_listen();
            let pac_listen = cfg.effective_pac_listen();
            set_app_apk_path(cfg.app_apk_path.as_deref());
            let rules = Arc::new(RuleEngine::new(
                cfg.effective_routing_mode(),
                cfg.block_ads,
                &cfg.custom_rules,
                cfg.portal_host.as_deref(),
            ));

            let endpoint_opt = match cfg.node {
                Some(ref n) if n.has_server() => Some(n.to_endpoint()?),
                _ => None,
            };

            let mut guard = router_slot()
                .lock()
                .map_err(|_| anyhow!("router lock poisoned"))?;
            guard.stats.clear_error();

            // Stop existing servers cleanly before rebinding (guarantees zero port conflict on reload).
            if let Some(mut old_proxy) = guard.proxy.take() {
                old_proxy.stop();
            }
            if let Some(mut old_pac) = guard.pac.take() {
                old_pac.stop();
            }

            guard.proxy_listen_configured = proxy_listen.clone();
            guard.pac_listen_configured = pac_listen.clone();

            let stats = Arc::clone(&guard.stats);
            let proxy_port = if let Some(ep) = endpoint_opt {
                let server = ProxyServer::start(
                    &proxy_listen,
                    ep,
                    Arc::clone(&rules),
                    Arc::clone(&stats),
                )
                .map_err(|e| {
                    stats.set_error(e.to_string());
                    e
                })?;
                let actual_port = server.listen_addr().port();
                guard.proxy = Some(server);
                actual_port
            } else {
                stats.log("starting PAC-only mode (no REALITY node configured)");
                parse_port_from_listen(&proxy_listen, 1080)
            };

            let pac_server = PacServer::start(&pac_listen, proxy_port, rules, Arc::clone(&stats))
                .map_err(|e| {
                    if let Some(mut p) = guard.proxy.take() {
                        p.stop();
                    }
                    stats.set_error(e.to_string());
                    e
                })?;
            guard.pac = Some(pac_server);

            Ok(snapshot_router(&guard))
        })();

        match res {
            Ok(v) => ok_json(v),
            Err(e) => err_json(e),
        }
    }

    pub fn stop_router() -> String {
        let mut guard = match router_slot().lock() {
            Ok(g) => g,
            Err(_) => return err_json("router lock poisoned"),
        };
        if let Some(mut p) = guard.proxy.take() {
            p.stop();
        }
        if let Some(mut pac) = guard.pac.take() {
            pac.stop();
        }
        guard.stats.log("router stopped");
        ok_json(snapshot_router(&guard))
    }

    pub fn get_router_status() -> String {
        match router_slot().lock() {
            Ok(guard) => ok_json(snapshot_router(&guard)),
            Err(_) => err_json("router lock poisoned"),
        }
    }

    pub fn test_router_node(config_json: &str) -> String {
        match portal::test_router_node(config_json) {
            Ok(v) => ok_json(v),
            Err(e) => err_json(e),
        }
    }

    pub fn probe_portal(probe_url: &str) -> String {
        match portal::probe_portal(probe_url) {
            Ok(v) => ok_json(v),
            Err(e) => err_json(e),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{Read, Write};
    use std::net::{TcpListener, TcpStream};
    use tempfile::TempDir;

    fn pick_free_port() -> u16 {
        TcpListener::bind("127.0.0.1:0")
            .unwrap()
            .local_addr()
            .unwrap()
            .port()
    }

    fn mesh_test_lock() -> std::sync::MutexGuard<'static, ()> {
        static LOCK: OnceLock<Mutex<()>> = OnceLock::new();
        LOCK.get_or_init(|| Mutex::new(())).lock().unwrap_or_else(|e| e.into_inner())
    }

    #[test]
    fn mesh_start_stop_restart_releases_web_port() {
        let _guard = mesh_test_lock();
        let dir = TempDir::new().unwrap();
        let data = dir.path().join("data");
        let recv = dir.path().join("recv");
        let web_port = pick_free_port();

        // Start 1
        let s1 = RouterBridge::start_mesh_with_options(
            "RouterTest",
            data.to_str().unwrap(),
            recv.to_str().unwrap(),
            "",
            0,
            0,
            web_port,
            false,
            true,
        );
        let j1: serde_json::Value = serde_json::from_str(&s1).unwrap();
        assert_eq!(j1["ok"], true, "start 1 failed: {s1}");
        assert_eq!(j1["data"]["running"], true);
        assert_eq!(j1["data"]["web_port"], web_port);
        assert_eq!(j1["data"]["pairing_code"].as_str().unwrap().len(), 6);

        // Verify WebUI port serves MeshVerse (/), LocalMesh (/mesh), and /api/info
        let mut sock = TcpStream::connect(("127.0.0.1", web_port)).unwrap();
        sock.write_all(b"GET /api/info HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
            .unwrap();
        let mut resp = String::new();
        sock.read_to_string(&mut resp).unwrap();
        assert!(resp.starts_with("HTTP/1.1 200 OK"), "unexpected /api/info resp: {resp}");
        assert!(resp.contains("RouterTest"), "expected LocalMesh info JSON");

        let mut sock_root = TcpStream::connect(("127.0.0.1", web_port)).unwrap();
        sock_root
            .write_all(b"GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
            .unwrap();
        let mut resp_root = String::new();
        sock_root.read_to_string(&mut resp_root).unwrap();
        assert!(resp_root.starts_with("HTTP/1.1 200 OK"));
        assert!(resp_root.contains("MeshVerse"));

        let mut sock_mesh = TcpStream::connect(("127.0.0.1", web_port)).unwrap();
        sock_mesh
            .write_all(b"GET /mesh HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
            .unwrap();
        let mut resp_mesh = String::new();
        sock_mesh.read_to_string(&mut resp_mesh).unwrap();
        assert!(resp_mesh.starts_with("HTTP/1.1 200 OK"));
        assert!(resp_mesh.contains("MeshVerse"));

        // Stop
        let st = RouterBridge::stop_mesh();
        let sj: serde_json::Value = serde_json::from_str(&st).unwrap();
        assert_eq!(sj["ok"], true);

        let info_stopped: serde_json::Value =
            serde_json::from_str(&RouterBridge::get_mesh_info()).unwrap();
        assert_eq!(info_stopped["ok"], true);
        assert_eq!(info_stopped["data"]["running"], false);

        // Restart immediately on the EXACT same web_port (must not fail with AddrInUse!)
        let s2 = RouterBridge::start_mesh_with_options(
            "RouterTest2",
            data.to_str().unwrap(),
            recv.to_str().unwrap(),
            "",
            0,
            0,
            web_port,
            false,
            true,
        );
        let j2: serde_json::Value = serde_json::from_str(&s2).unwrap();
        assert_eq!(j2["ok"], true, "restart failed (port leak?): {s2}");
        assert_eq!(j2["data"]["web_port"], web_port);

        // Reject public IP on pair
        let rej: serde_json::Value =
            serde_json::from_str(&RouterBridge::pair_with("1.1.1.1:7777", "123456")).unwrap();
        assert_eq!(rej["ok"], false);

        let _ = RouterBridge::stop_mesh();
    }

    #[test]
    fn pac_host_validation_blocks_injection_and_supports_ipv6() {
        assert_eq!(
            pac::validate_and_extract_host("192.168.43.1:8088").unwrap(),
            "192.168.43.1"
        );
        assert_eq!(
            pac::validate_and_extract_host("router.local").unwrap(),
            "router.local"
        );
        assert_eq!(
            pac::validate_and_extract_host("[::1]:8088").unwrap(),
            "[::1]"
        );
        assert_eq!(
            pac::validate_and_extract_host("[2001:db8::1]").unwrap(),
            "[2001:db8::1]"
        );

        for bad in [
            "",
            "evil.com';alert(1)//",
            "192.168.1.1:8088'; return 'DIRECT'; //",
            "[::1];alert(1)",
            "192.168.1.1:99999",
            "192.168.1.1:0",
            "foo bar",
            "a..b.com",
            "-bad.com",
            "fe80::1",
        ] {
            assert!(
                pac::validate_and_extract_host(bad).is_err(),
                "expected rejection for Host={bad:?}"
            );
        }

        let script = pac::build_pac_script("[::1]", 1080);
        assert!(script.contains("PROXY [::1]:1080; SOCKS5 [::1]:1080; DIRECT"));
        assert!(script.contains("FOREIGN_IPS"), "default foreign_apps PAC should check TG/DNS IPs");
        assert!(script.contains("inIpRanges(h, FOREIGN_IPS)"), "foreign_apps PAC should route TG IPs");
        assert!(script.contains("return 'DIRECT';\n}\n"), "foreign_apps PAC should default to DIRECT");
        assert!(!script.contains("isInNet"), "PAC must never call blocking isInNet()");
        assert!(!script.contains("dnsResolve"), "PAC must never call blocking dnsResolve()");

        let r_global = RuleEngine::new(router_rules::RoutingMode::Global, false, "", None);
        let pac_global = pac::build_pac_template(&r_global, 1080);
        assert!(!pac_global.contains("isInNet"));
        assert!(pac_global.contains("'PROXY __PROXY_HOST__:1080; SOCKS5 __PROXY_HOST__:1080'"));

        let r_direct = RuleEngine::new(router_rules::RoutingMode::Direct, false, "", None);
        let pac_direct = pac::build_pac_template(&r_direct, 1080);
        assert_eq!(pac_direct, "function FindProxyForURL(url, host) {\n  return 'DIRECT';\n}\n");
    }

    fn router_test_lock() -> std::sync::MutexGuard<'static, ()> {
        static LOCK: OnceLock<Mutex<()>> = OnceLock::new();
        LOCK.get_or_init(|| Mutex::new(())).lock().unwrap_or_else(|e| e.into_inner())
    }

    #[test]
    fn router_pac_only_lifecycle_and_http_injection_rejected() {
        let _guard = router_test_lock();
        let pac_port = pick_free_port();
        let cfg = serde_json::json!({
            "proxy_listen": "127.0.0.1:1080",
            "pac_listen": format!("127.0.0.1:{pac_port}"),
            "node": null
        });
        let started: serde_json::Value =
            serde_json::from_str(&RouterBridge::start_router(&cfg.to_string())).unwrap();
        assert_eq!(started["ok"], true, "start_router failed: {started}");
        assert_eq!(started["data"]["pac_running"], true);
        assert_eq!(started["data"]["proxy_running"], false);
        assert_eq!(started["data"]["node_configured"], false);

        // Valid IPv4 Host
        let mut s = TcpStream::connect(("127.0.0.1", pac_port)).unwrap();
        s.write_all(b"GET /proxy.pac HTTP/1.1\r\nHost: 192.168.43.1:8088\r\nConnection: close\r\n\r\n")
            .unwrap();
        let mut resp = String::new();
        s.read_to_string(&mut resp).unwrap();
        assert!(resp.starts_with("HTTP/1.1 200 OK"));
        assert!(resp.contains("PROXY 192.168.43.1:1080; SOCKS5 192.168.43.1:1080; DIRECT"));

        // Valid IPv6 Host
        let mut s2 = TcpStream::connect(("127.0.0.1", pac_port)).unwrap();
        s2.write_all(b"GET /proxy.pac HTTP/1.1\r\nHost: [2001:db8::42]:8088\r\nConnection: close\r\n\r\n")
            .unwrap();
        let mut resp2 = String::new();
        s2.read_to_string(&mut resp2).unwrap();
        assert!(resp2.starts_with("HTTP/1.1 200 OK"));
        assert!(resp2.contains("PROXY [2001:db8::42]:1080; SOCKS5 [2001:db8::42]:1080; DIRECT"));

        // Malicious Host injection -> must return 400
        let mut s3 = TcpStream::connect(("127.0.0.1", pac_port)).unwrap();
        s3.write_all(b"GET /proxy.pac HTTP/1.1\r\nHost: evil';alert(1)//\r\nConnection: close\r\n\r\n")
            .unwrap();
        let mut resp3 = String::new();
        s3.read_to_string(&mut resp3).unwrap();
        assert!(resp3.starts_with("HTTP/1.1 400 Bad Request"), "got: {resp3}");

        // /health endpoint
        let mut s4 = TcpStream::connect(("127.0.0.1", pac_port)).unwrap();
        s4.write_all(b"GET /health HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
            .unwrap();
        let mut resp4 = String::new();
        s4.read_to_string(&mut resp4).unwrap();
        assert!(resp4.starts_with("HTTP/1.1 200 OK"));
        assert!(resp4.contains(r#""ok":true"#));

        let status: serde_json::Value =
            serde_json::from_str(&RouterBridge::get_router_status()).unwrap();
        assert_eq!(status["ok"], true);
        assert_eq!(status["data"]["pac_running"], true);

        let stopped: serde_json::Value =
            serde_json::from_str(&RouterBridge::stop_router()).unwrap();
        assert_eq!(stopped["ok"], true);
        assert_eq!(stopped["data"]["pac_running"], false);
        assert_eq!(stopped["data"]["proxy_running"], false);
    }

    #[test]
    fn portal_probe_parses_204_302_and_200_captive() {
        let r204 = portal::parse_portal_http_response(b"HTTP/1.1 204 No Content\r\n\r\n", 12)
            .unwrap();
        assert!(r204.online);
        assert!(!r204.captive_portal);
        assert_eq!(r204.status_code, 204);

        let r302 = portal::parse_portal_http_response(
            b"HTTP/1.1 302 Found\r\nLocation: http://10.0.0.1/login\r\n\r\n",
            25,
        )
        .unwrap();
        assert!(!r302.online);
        assert!(r302.captive_portal);
        assert_eq!(r302.status_code, 302);
        assert_eq!(r302.redirect_url, "http://10.0.0.1/login");

        let r200_portal = portal::parse_portal_http_response(
            b"HTTP/1.1 200 OK\r\n\r\n<script>location.href='http://portal.edu/auth'</script>",
            18,
        )
        .unwrap();
        assert!(!r200_portal.online);
        assert!(r200_portal.captive_portal);
        assert_eq!(r200_portal.redirect_url, "http://portal.edu/auth");

        // End-to-end TCP probe against local stub
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let server = std::thread::spawn(move || {
            if let Ok((mut s, _)) = listener.accept() {
                let mut buf = [0u8; 512];
                let _ = s.read(&mut buf);
                let _ = s.write_all(b"HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n");
            }
        });
        let probe: serde_json::Value = serde_json::from_str(&RouterBridge::probe_portal(&format!(
            "http://127.0.0.1:{port}/generate_204"
        )))
        .unwrap();
        server.join().unwrap();
        assert_eq!(probe["ok"], true, "probe failed: {probe}");
        assert_eq!(probe["data"]["online"], true);
        assert_eq!(probe["data"]["captive_portal"], false);
        assert_eq!(probe["data"]["status_code"], 204);
    }

    #[test]
    fn router_proxy_start_reload_stop_no_port_conflict() {
        let _guard = router_test_lock();
        let proxy_port = pick_free_port();
        let pac_port = pick_free_port();
        let cfg = serde_json::json!({
            "proxy_listen": format!("127.0.0.1:{proxy_port}"),
            "pac_listen": format!("127.0.0.1:{pac_port}"),
            "node": {
                "server": "127.0.0.1",
                "port": 443,
                "uuid": "00000000-0000-0000-0000-000000000001",
                "sni": "example.com",
                "pubkey": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "short_id": "01020304",
                "xhttp_host": "example.com",
                "xhttp_path": "/xhttp"
            }
        });
        let s1: serde_json::Value =
            serde_json::from_str(&RouterBridge::start_router(&cfg.to_string())).unwrap();
        assert_eq!(s1["ok"], true, "start proxy failed: {s1}");
        assert_eq!(s1["data"]["proxy_running"], true);
        assert_eq!(s1["data"]["pac_running"], true);
        assert_eq!(s1["data"]["node_configured"], true);
        assert_eq!(s1["data"]["node_server"], "127.0.0.1:443");

        // Reload on the exact same ports (must not fail with AddrInUse)
        let s2: serde_json::Value =
            serde_json::from_str(&RouterBridge::start_router(&cfg.to_string())).unwrap();
        assert_eq!(s2["ok"], true, "reload proxy failed: {s2}");
        assert_eq!(s2["data"]["proxy_running"], true);

        let stopped: serde_json::Value =
            serde_json::from_str(&RouterBridge::stop_router()).unwrap();
        assert_eq!(stopped["ok"], true);
        assert_eq!(stopped["data"]["proxy_running"], false);
        assert_eq!(stopped["data"]["pac_running"], false);
    }

    #[test]
    fn ipv4_first_ordering_puts_v4_before_v6() {
        let v6a: SocketAddr = "[2001:db8::1]:80".parse().unwrap();
        let v4a: SocketAddr = "1.2.3.4:80".parse().unwrap();
        let v6b: SocketAddr = "[::1]:80".parse().unwrap();
        let v4b: SocketAddr = "5.6.7.8:80".parse().unwrap();
        let ordered = proxy::order_addrs_ipv4_first(vec![v6a, v4a, v6b, v4b]);
        assert_eq!(ordered, vec![v4a, v4b, v6a, v6b]);
    }

    #[test]
    fn meshverse_airdrop_blocks_traversal_and_serves_upload_download() {
        let _guard = mesh_test_lock();
        // Filename sanitizer
        for bad in ["", ".", "..", "../etc/passwd", "a/b.txt", "a\\b.txt", ".secret", "c:foo"] {
            assert!(
                meshverse::sanitize_airdrop_filename(bad).is_err(),
                "expected rejection for {bad:?}"
            );
        }
        assert_eq!(
            meshverse::sanitize_airdrop_filename("你好世界_test.png").unwrap(),
            "你好世界_test.png"
        );

        let dir = TempDir::new().unwrap();
        let web_port = pick_free_port();
        let s = RouterBridge::start_mesh_with_options(
            "DropTest",
            dir.path().join("data").to_str().unwrap(),
            dir.path().join("recv").to_str().unwrap(),
            "",
            0,
            0,
            web_port,
            false,
            true,
        );
        let j: serde_json::Value = serde_json::from_str(&s).unwrap();
        assert_eq!(j["ok"], true, "{s}");

        // Reject traversal on GET /api/verse/drop/..%2Fsecret
        let mut s_bad = TcpStream::connect(("127.0.0.1", web_port)).unwrap();
        s_bad
            .write_all(
                b"GET /api/verse/drop/..%2Fsecret HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n",
            )
            .unwrap();
        let mut bad_resp = String::new();
        s_bad.read_to_string(&mut bad_resp).unwrap();
        assert!(
            bad_resp.starts_with("HTTP/1.1 400") || bad_resp.starts_with("HTTP/1.1 404"),
            "traversal should be rejected, got: {bad_resp}"
        );

        // Multipart upload round-trip
        let boundary = "----LMTestBoundary";
        let body = format!(
            "--{boundary}\r\n\
             Content-Disposition: form-data; name=\"files\"; filename=\"hello.txt\"\r\n\
             Content-Type: text/plain\r\n\r\n\
             hello-meshverse!\r\n\
             --{boundary}--\r\n"
        );
        let req = format!(
            "POST /api/verse/drop HTTP/1.1\r\n\
             Host: 127.0.0.1\r\n\
             Content-Type: multipart/form-data; boundary={boundary}\r\n\
             Content-Length: {}\r\n\
             Connection: close\r\n\r\n{body}",
            body.len()
        );
        let mut s_up = TcpStream::connect(("127.0.0.1", web_port)).unwrap();
        s_up.write_all(req.as_bytes()).unwrap();
        let mut up_resp = String::new();
        s_up.read_to_string(&mut up_resp).unwrap();
        assert!(up_resp.starts_with("HTTP/1.1 200 OK"), "upload failed: {up_resp}");
        assert!(up_resp.contains("hello.txt"));

        // Download uploaded file
        let mut s_dl = TcpStream::connect(("127.0.0.1", web_port)).unwrap();
        s_dl.write_all(
            b"GET /api/verse/drop/hello.txt HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n",
        )
        .unwrap();
        let mut dl_resp = String::new();
        s_dl.read_to_string(&mut dl_resp).unwrap();
        assert!(dl_resp.starts_with("HTTP/1.1 200 OK"), "download failed: {dl_resp}");
        assert!(dl_resp.ends_with("hello-meshverse!"));

        // Traversal inside multipart filename must be rejected with 400
        let evil_body = format!(
            "--{boundary}\r\n\
             Content-Disposition: form-data; name=\"files\"; filename=\"../evil.txt\"\r\n\
             Content-Type: text/plain\r\n\r\npwn\r\n--{boundary}--\r\n"
        );
        let evil_req = format!(
            "POST /api/verse/drop HTTP/1.1\r\n\
             Host: 127.0.0.1\r\n\
             Content-Type: multipart/form-data; boundary={boundary}\r\n\
             Content-Length: {}\r\n\
             Connection: close\r\n\r\n{evil_body}",
            evil_body.len()
        );
        let mut s_evil = TcpStream::connect(("127.0.0.1", web_port)).unwrap();
        s_evil.write_all(evil_req.as_bytes()).unwrap();
        let mut evil_resp = String::new();
        s_evil.read_to_string(&mut evil_resp).unwrap();
        assert!(evil_resp.starts_with("HTTP/1.1 400"), "evil upload should 400: {evil_resp}");

        let _ = RouterBridge::stop_mesh();
    }

    #[test]
    fn meshverse_https_mirror_boots_and_shuts_down() {
        let dir = TempDir::new().unwrap();
        let mut cfg = NodeConfig::new(
            "TlsTest".into(),
            dir.path().join("data"),
            dir.path().join("recv"),
        );
        cfg.quic_port = 0;
        cfg.discovery_port = 0;
        cfg.enable_discovery = false;
        let node = runtime().block_on(MeshNode::start(cfg)).unwrap();
        let verse = VerseState::new(&node.config.receive_dir, 7788, 0);
        let app = build_unified_router(Arc::clone(&node), verse);
        let started = runtime().block_on(try_start_https_mirror(app, 0));
        let (port, tx, task) = started.expect("HTTPS mirror should bind on ephemeral port");
        assert!(port > 0);
        let _ = tx.send(());
        let _ = runtime().block_on(task);
        node.shutdown();
    }

    #[test]
    fn meshverse_ws_handshake_and_chat_canvas_signaling() {
        let _guard = mesh_test_lock();
        let dir = TempDir::new().unwrap();
        let web_port = pick_free_port();
        let s = RouterBridge::start_mesh_with_options(
            "WsTest",
            dir.path().join("data").to_str().unwrap(),
            dir.path().join("recv").to_str().unwrap(),
            "",
            0,
            0,
            web_port,
            false,
            true,
        );
        let j: serde_json::Value = serde_json::from_str(&s).unwrap();
        assert_eq!(j["ok"], true, "{s}");

        // Verify real HTTP->WebSocket upgrade returns 101 Switching Protocols
        let mut sock = TcpStream::connect(("127.0.0.1", web_port)).unwrap();
        sock.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
        sock.write_all(
            b"GET /ws/verse HTTP/1.1\r\n\
              Host: 127.0.0.1\r\n\
              Upgrade: websocket\r\n\
              Connection: Upgrade\r\n\
              Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\
              Sec-WebSocket-Version: 13\r\n\r\n",
        )
        .unwrap();
        let mut buf = [0u8; 512];
        let n = sock.read(&mut buf).unwrap();
        let hdr = String::from_utf8_lossy(&buf[..n]);
        assert!(
            hdr.starts_with("HTTP/1.1 101 Switching Protocols"),
            "expected WS 101 upgrade, got: {hdr}"
        );
        drop(sock);

        let _ = RouterBridge::stop_mesh();
    }

    #[test]
    fn connected_clients_and_app_apk_endpoint() {
        let _guard = mesh_test_lock();
        let dir = TempDir::new().unwrap();
        let web_port = pick_free_port();
        let s = RouterBridge::start_mesh_with_options(
            "ClientTrackTest",
            dir.path().join("data").to_str().unwrap(),
            dir.path().join("recv").to_str().unwrap(),
            "",
            0,
            0,
            web_port,
            false,
            true,
        );
        assert_eq!(serde_json::from_str::<serde_json::Value>(&s).unwrap()["ok"], true);

        // Verify connected_clients & verse_online_count present in status JSON
        {
            let guard = router_slot().lock().unwrap();
            guard
                .stats
                .record_proxy_client("10.42.0.10".parse().unwrap());
            guard
                .stats
                .record_proxy_client("127.0.0.1".parse().unwrap()); // loopback ignored
        }
        let st: serde_json::Value =
            serde_json::from_str(&RouterBridge::get_router_status()).unwrap();
        assert_eq!(st["ok"], true);
        let clients = st["data"]["connected_clients"].as_array().unwrap();
        assert!(clients.iter().any(|c| c["ip"] == "10.42.0.10" && c["source"] == "proxy"));
        assert!(!clients.iter().any(|c| c["ip"] == "127.0.0.1"));
        assert_eq!(st["data"]["verse_online_count"], 0);

        // Non-.apk path rejected -> GET /api/verse/app.apk returns 404
        let txt_path = dir.path().join("not_apk.txt");
        std::fs::write(&txt_path, b"hello").unwrap();
        set_app_apk_path(Some(txt_path.to_str().unwrap()));
        let mut s404 = TcpStream::connect(("127.0.0.1", web_port)).unwrap();
        s404.write_all(
            b"GET /api/verse/app.apk HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n",
        )
        .unwrap();
        let mut r404 = String::new();
        s404.read_to_string(&mut r404).unwrap();
        assert!(r404.starts_with("HTTP/1.1 404"), "expected 404 for non-apk: {r404}");

        // Valid .apk path -> 200 OK with android package MIME
        let apk_path = dir.path().join("base.apk");
        std::fs::write(&apk_path, b"PK\x03\x04FAKEAPK").unwrap();
        set_app_apk_path(Some(apk_path.to_str().unwrap()));
        let mut s200 = TcpStream::connect(("127.0.0.1", web_port)).unwrap();
        s200.write_all(
            b"GET /api/verse/app.apk HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n",
        )
        .unwrap();
        let mut r200 = Vec::new();
        s200.read_to_end(&mut r200).unwrap();
        let r200_str = String::from_utf8_lossy(&r200);
        assert!(r200_str.starts_with("HTTP/1.1 200 OK"), "got: {r200_str}");
        assert!(r200_str.contains("application/vnd.android.package-archive"));
        set_app_apk_path(None);

        let _ = RouterBridge::stop_mesh();
    }
}
