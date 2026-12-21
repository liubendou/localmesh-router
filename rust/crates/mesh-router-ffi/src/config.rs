use crate::router_rules::RoutingMode;
use anyhow::{anyhow, Result};
use mini_reality_xhttp::{decode_hex_bytes, decode_reality_pubkey, parse_uuid, NodeEndpoint};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, VecDeque};
use std::net::IpAddr;
use std::sync::atomic::{AtomicU64, AtomicUsize};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

pub const DEFAULT_PROXY_LISTEN: &str = "0.0.0.0:1080";
pub const DEFAULT_PAC_LISTEN: &str = "0.0.0.0:8088";
const MAX_RECENT_LOGS: usize = 40;
pub const PROXY_CLIENT_TTL: Duration = Duration::from_secs(300);

fn default_routing_mode() -> String {
    "foreign_apps".to_string()
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct NodeConfigJson {
    #[serde(default)]
    pub server: String,
    #[serde(default)]
    pub port: u16,
    #[serde(default)]
    pub uuid: String,
    #[serde(default)]
    pub sni: String,
    #[serde(default)]
    pub pubkey: String,
    #[serde(default)]
    pub short_id: Option<String>,
    #[serde(default)]
    pub xhttp_host: Option<String>,
    #[serde(default)]
    pub xhttp_path: Option<String>,
}

impl NodeConfigJson {
    pub fn has_server(&self) -> bool {
        !self.server.trim().is_empty()
    }

    pub fn to_endpoint(&self) -> Result<NodeEndpoint> {
        let server = self.server.trim();
        if server.is_empty() {
            return Err(anyhow!("node.server is empty"));
        }
        if self.port == 0 {
            return Err(anyhow!("node.port must be 1..=65535"));
        }
        let sni = self.sni.trim();
        if sni.is_empty() {
            return Err(anyhow!("node.sni is empty"));
        }
        let uuid = parse_uuid(self.uuid.trim())
            .map_err(|e| anyhow!("invalid node.uuid: {e}"))?;
        let public_key = decode_reality_pubkey(self.pubkey.trim())
            .map_err(|e| anyhow!("invalid node.pubkey: {e}"))?;
        let short_id = decode_hex_bytes(self.short_id.as_deref().unwrap_or(""))
            .map_err(|e| anyhow!("invalid node.short_id: {e}"))?;
        let xhttp_host_raw = self.xhttp_host.as_deref().unwrap_or("").trim();
        let xhttp_host = if xhttp_host_raw.is_empty() {
            sni.to_string()
        } else {
            xhttp_host_raw.to_string()
        };
        let xhttp_path_raw = self.xhttp_path.as_deref().unwrap_or("/").trim();
        let xhttp_path = if xhttp_path_raw.is_empty() {
            "/".to_string()
        } else {
            xhttp_path_raw.to_string()
        };

        Ok(NodeEndpoint {
            server: server.to_string(),
            port: self.port,
            uuid,
            server_name: sni.to_string(),
            public_key,
            short_id,
            xhttp_host,
            xhttp_path,
        })
    }
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct RouterConfigJson {
    #[serde(default)]
    pub proxy_listen: Option<String>,
    #[serde(default)]
    pub pac_listen: Option<String>,
    #[serde(default)]
    pub node: Option<NodeConfigJson>,
    #[serde(default = "default_routing_mode")]
    pub routing_mode: String,
    #[serde(default)]
    pub block_ads: bool,
    #[serde(default)]
    pub custom_rules: String,
    #[serde(default)]
    pub portal_host: Option<String>,
    #[serde(default)]
    pub app_apk_path: Option<String>,
}

impl RouterConfigJson {
    pub fn effective_proxy_listen(&self) -> String {
        match self.proxy_listen.as_deref().map(str::trim) {
            Some(s) if !s.is_empty() => s.to_string(),
            _ => DEFAULT_PROXY_LISTEN.to_string(),
        }
    }

    pub fn effective_pac_listen(&self) -> String {
        match self.pac_listen.as_deref().map(str::trim) {
            Some(s) if !s.is_empty() => s.to_string(),
            _ => DEFAULT_PAC_LISTEN.to_string(),
        }
    }

    pub fn effective_routing_mode(&self) -> RoutingMode {
        RoutingMode::parse(&self.routing_mode)
    }
}

pub fn parse_port_from_listen(listen: &str, default_port: u16) -> u16 {
    if let Ok(addr) = listen.trim().parse::<std::net::SocketAddr>() {
        return addr.port();
    }
    if let Some((_, p)) = listen.trim().rsplit_once(':') {
        if let Ok(port) = p.parse::<u16>() {
            return port;
        }
    }
    default_port
}

#[derive(Debug, Clone, Serialize)]
pub struct ConnectedClientInfo {
    pub ip: String,
    pub source: String,
    pub label: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct RouterStatusSnapshot {
    pub proxy_running: bool,
    pub pac_running: bool,
    pub proxy_listen: String,
    pub pac_listen: String,
    pub node_configured: bool,
    pub node_server: String,
    pub active_connections: usize,
    pub total_connections: u64,
    pub bytes_up: u64,
    pub bytes_down: u64,
    pub last_error: String,
    pub recent_logs: Vec<String>,
    pub connected_clients: Vec<ConnectedClientInfo>,
    pub verse_online_count: usize,
}

pub struct RouterStats {
    pub active_connections: AtomicUsize,
    pub total_connections: AtomicU64,
    pub bytes_up: AtomicU64,
    pub bytes_down: AtomicU64,
    last_error: Mutex<String>,
    recent_logs: Mutex<VecDeque<String>>,
    proxy_clients: Mutex<HashMap<String, Instant>>,
}

impl Default for RouterStats {
    fn default() -> Self {
        Self {
            active_connections: AtomicUsize::new(0),
            total_connections: AtomicU64::new(0),
            bytes_up: AtomicU64::new(0),
            bytes_down: AtomicU64::new(0),
            last_error: Mutex::new(String::new()),
            recent_logs: Mutex::new(VecDeque::with_capacity(MAX_RECENT_LOGS)),
            proxy_clients: Mutex::new(HashMap::new()),
        }
    }
}

fn normalize_client_ip(ip: IpAddr) -> Option<String> {
    let norm = match ip {
        IpAddr::V6(v6) => v6.to_ipv4_mapped().map(IpAddr::V4).unwrap_or(IpAddr::V6(v6)),
        v4 => v4,
    };
    if norm.is_loopback() || norm.is_unspecified() {
        return None;
    }
    Some(norm.to_string())
}

impl RouterStats {
    pub fn new() -> Arc<Self> {
        Arc::new(Self::default())
    }

    pub fn record_proxy_client(&self, ip: IpAddr) {
        let Some(key) = normalize_client_ip(ip) else {
            return;
        };
        if let Ok(mut map) = self.proxy_clients.lock() {
            map.insert(key, Instant::now());
        }
    }

    pub fn recent_proxy_clients(&self, max_age: Duration) -> Vec<String> {
        let Ok(mut map) = self.proxy_clients.lock() else {
            return Vec::new();
        };
        let now = Instant::now();
        map.retain(|_, ts| now.saturating_duration_since(*ts) <= max_age);
        let mut keys: Vec<String> = map.keys().cloned().collect();
        keys.sort();
        keys
    }

    pub fn log(&self, msg: impl AsRef<str>) {
        let secs = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs();
        let line = format!("[{secs}] {}", msg.as_ref());
        if let Ok(mut logs) = self.recent_logs.lock() {
            if logs.len() >= MAX_RECENT_LOGS {
                logs.pop_front();
            }
            logs.push_back(line);
        }
    }

    pub fn set_error(&self, err: impl Into<String>) {
        let s = err.into();
        self.log(format!("ERROR: {s}"));
        if let Ok(mut guard) = self.last_error.lock() {
            *guard = s;
        }
    }

    pub fn clear_error(&self) {
        if let Ok(mut guard) = self.last_error.lock() {
            guard.clear();
        }
    }

    pub fn last_error(&self) -> String {
        self.last_error
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default()
    }

    pub fn recent_logs(&self) -> Vec<String> {
        self.recent_logs
            .lock()
            .map(|g| g.iter().cloned().collect())
            .unwrap_or_default()
    }
}
