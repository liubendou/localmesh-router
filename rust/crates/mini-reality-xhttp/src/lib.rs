pub mod h2_mux;
pub mod reality_tls;
pub mod vless;

pub use h2_mux::{H2VlessReader, H2VlessStream, H2VlessWriter, H2XhttpClient, XhttpConfig};
pub use reality_tls::{connect_reality_split, HandshakeInfo, RealityConfig, RealityReader, RealityWriter};
pub use vless::{parse_uuid, VlessAddr, VlessTarget};

use std::io::{self, BufReader};
use std::net::{TcpStream, ToSocketAddrs};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

/// Number of persistent REALITY+H2 tunnels in the round-robin pool (breaks single-TCP HoL blocking).
const TUNNEL_POOL_SIZE: usize = 2;
const BACKOFF_INITIAL_MS: u64 = 200;
const BACKOFF_MAX_MS: u64 = 2_000;

/// Complete node configuration for VLESS + XHTTP (stream-one) + HTTP/2 + REALITY.
#[derive(Debug, Clone)]
pub struct NodeEndpoint {
    pub server: String,
    pub port: u16,
    pub uuid: [u8; 16],
    pub server_name: String,
    pub public_key: [u8; 32],
    pub short_id: Vec<u8>,
    pub xhttp_host: String,
    pub xhttp_path: String,
}

impl NodeEndpoint {
    pub fn connect_h2(&self, timeout: Duration) -> io::Result<(H2XhttpClient<RealityWriter<TcpStream>>, HandshakeInfo)> {
        let addr_str = format!("{}:{}", self.server, self.port);
        let sock_addr = addr_str
            .to_socket_addrs()?
            .next()
            .ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, format!("cannot resolve {addr_str}")))?;
        let tcp = TcpStream::connect_timeout(&sock_addr, timeout)?;
        let _ = tcp.set_nodelay(true);
        let _ = tcp.set_read_timeout(Some(Duration::from_secs(35)));
        let _ = tcp.set_write_timeout(Some(Duration::from_secs(15)));
        let tcp_reader = BufReader::with_capacity(65_536, tcp.try_clone()?);
        let shutdown_tcp = tcp.try_clone().ok();

        let unix_secs = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs() as u32;

        let rcfg = RealityConfig {
            server_name: self.server_name.clone(),
            public_key: self.public_key,
            short_id: self.short_id.clone(),
            alpn: "h2".to_string(),
        };
        let (r_reader, r_writer, info) = connect_reality_split(tcp_reader, tcp, &rcfg, unix_secs)?;

        let host = if self.xhttp_host.is_empty() {
            self.server_name.clone()
        } else {
            self.xhttp_host.clone()
        };
        let xcfg = XhttpConfig {
            host,
            path: self.xhttp_path.clone(),
            uuid: self.uuid,
        };
        let client = H2XhttpClient::start_with_heartbeat(
            r_reader,
            r_writer,
            xcfg,
            shutdown_tcp,
            Duration::from_secs(20),
            Duration::from_secs(10),
        )?;
        Ok((client, info))
    }
}

struct PoolSlot {
    client: Option<H2XhttpClient<RealityWriter<TcpStream>>>,
    next_retry_at: Option<Instant>,
    backoff_ms: u64,
}

impl Default for PoolSlot {
    fn default() -> Self {
        Self {
            client: None,
            next_retry_at: None,
            backoff_ms: BACKOFF_INITIAL_MS,
        }
    }
}

/// Auto-reconnecting multi-tunnel pool: keeps up to 2 persistent REALITY+H2 tunnels
/// alive and distributes streams round-robin to mitigate single-TCP head-of-line blocking.
pub struct TunnelManager {
    endpoint: NodeEndpoint,
    slots: [Mutex<PoolSlot>; TUNNEL_POOL_SIZE],
    next_idx: AtomicUsize,
}

impl TunnelManager {
    pub fn new(endpoint: NodeEndpoint) -> Arc<Self> {
        Arc::new(Self {
            endpoint,
            slots: std::array::from_fn(|_| Mutex::new(PoolSlot::default())),
            next_idx: AtomicUsize::new(0),
        })
    }

    pub fn open_stream(
        &self,
        target: &VlessTarget,
        initial_payload: &[u8],
    ) -> io::Result<H2VlessStream<RealityWriter<TcpStream>>> {
        let start = self.next_idx.fetch_add(1, Ordering::Relaxed) % TUNNEL_POOL_SIZE;

        // Fast path: try live multiplexed H2 tunnels starting from the round-robin slot.
        for offset in 0..TUNNEL_POOL_SIZE {
            let idx = (start + offset) % TUNNEL_POOL_SIZE;
            if let Some(client) = self.get_live_client(idx) {
                if let Ok(stream) = client.open_vless_stream(target, initial_payload) {
                    return Ok(stream);
                }
                client.close();
            }
        }

        // Slow path: reconnect the selected slot (or fallback slot if backed off).
        let mut last_err = None;
        for offset in 0..TUNNEL_POOL_SIZE {
            let idx = (start + offset) % TUNNEL_POOL_SIZE;
            match self.reconnect_slot(idx, false) {
                Ok(client) => match client.open_vless_stream(target, initial_payload) {
                    Ok(stream) => return Ok(stream),
                    Err(e) => {
                        client.close();
                        last_err = Some(e);
                    }
                },
                Err(e) => last_err = Some(e),
            }
        }
        Err(last_err.unwrap_or_else(|| {
            io::Error::new(io::ErrorKind::NotConnected, "all H2 tunnel slots unavailable")
        }))
    }

    pub fn ensure_connected(&self) -> io::Result<HandshakeInfo> {
        let (client, info) = self.endpoint.connect_h2(Duration::from_secs(10))?;
        if let Ok(mut guard) = self.slots[0].lock() {
            if let Some(old) = guard.client.replace(client) {
                old.close();
            }
            guard.next_retry_at = None;
            guard.backoff_ms = BACKOFF_INITIAL_MS;
        }
        Ok(info)
    }

    pub fn shutdown(&self) {
        for slot in &self.slots {
            if let Ok(mut guard) = slot.lock() {
                if let Some(old) = guard.client.take() {
                    old.close();
                }
                guard.next_retry_at = None;
                guard.backoff_ms = BACKOFF_INITIAL_MS;
            }
        }
    }

    fn get_live_client(&self, idx: usize) -> Option<H2XhttpClient<RealityWriter<TcpStream>>> {
        let guard = self.slots[idx].lock().ok()?;
        let c = guard.client.as_ref()?;
        if c.is_alive() {
            Some(c.clone())
        } else {
            None
        }
    }

    fn reconnect_slot(
        &self,
        idx: usize,
        ignore_backoff: bool,
    ) -> io::Result<H2XhttpClient<RealityWriter<TcpStream>>> {
        let mut guard = self.slots[idx]
            .lock()
            .map_err(|_| io::Error::new(io::ErrorKind::Other, "tunnel lock poisoned"))?;
        if let Some(existing) = guard.client.as_ref() {
            if existing.is_alive() {
                return Ok(existing.clone());
            }
            existing.close();
            guard.client = None;
        }
        if !ignore_backoff {
            if let Some(retry_at) = guard.next_retry_at {
                if Instant::now() < retry_at {
                    return Err(io::Error::new(
                        io::ErrorKind::TimedOut,
                        "H2 tunnel reconnect in backoff",
                    ));
                }
            }
        }
        match self.endpoint.connect_h2(Duration::from_secs(10)) {
            Ok((client, _info)) => {
                guard.client = Some(client.clone());
                guard.next_retry_at = None;
                guard.backoff_ms = BACKOFF_INITIAL_MS;
                Ok(client)
            }
            Err(e) => {
                let wait = Duration::from_millis(guard.backoff_ms);
                guard.next_retry_at = Some(Instant::now() + wait);
                guard.backoff_ms = (guard.backoff_ms * 2).min(BACKOFF_MAX_MS);
                Err(e)
            }
        }
    }
}

/// Decodes URL-safe or standard Base64 (with or without padding) into 32-byte REALITY public key.
pub fn decode_reality_pubkey(raw: &str) -> io::Result<[u8; 32]> {
    let bytes = decode_base64_flex(raw.trim())?;
    if bytes.len() != 32 {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            format!("REALITY public key must decode to 32 bytes, got {}", bytes.len()),
        ));
    }
    let mut out = [0u8; 32];
    out.copy_from_slice(&bytes);
    Ok(out)
}

/// Decodes hex string (0..=16 hex chars) into REALITY short_id bytes.
pub fn decode_hex_bytes(raw: &str) -> io::Result<Vec<u8>> {
    let s = raw.trim();
    if s.is_empty() {
        return Ok(Vec::new());
    }
    if s.len() % 2 != 0 {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "hex string length must be even",
        ));
    }
    let mut out = Vec::with_capacity(s.len() / 2);
    for i in (0..s.len()).step_by(2) {
        let b = u8::from_str_radix(&s[i..i + 2], 16)
            .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "invalid hex byte"))?;
        out.push(b);
    }
    Ok(out)
}

fn decode_base64_flex(input: &str) -> io::Result<Vec<u8>> {
    let mut vals = Vec::with_capacity(input.len());
    for b in input.bytes() {
        match b {
            b'A'..=b'Z' => vals.push(b - b'A'),
            b'a'..=b'z' => vals.push(b - b'a' + 26),
            b'0'..=b'9' => vals.push(b - b'0' + 52),
            b'+' | b'-' => vals.push(62),
            b'/' | b'_' => vals.push(63),
            b'=' | b' ' | b'\r' | b'\n' => {}
            _ => {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidInput,
                    format!("invalid base64 byte: {b}"),
                ))
            }
        }
    }
    let mut out = Vec::with_capacity((vals.len() * 3) / 4);
    let mut i = 0;
    while i + 1 < vals.len() {
        let a = vals[i];
        let b = vals[i + 1];
        out.push((a << 2) | (b >> 4));
        if i + 2 < vals.len() {
            let c = vals[i + 2];
            out.push((b << 4) | (c >> 2));
            if i + 3 < vals.len() {
                let d = vals[i + 3];
                out.push((c << 6) | d);
            }
        }
        i += 4;
    }
    Ok(out)
}
