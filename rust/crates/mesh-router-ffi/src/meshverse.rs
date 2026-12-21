use crate::mdns::{list_lan_ifaces, ordered_lan_ips, pick_best_mdns_ipv4};
use anyhow::{anyhow, Result};
use axum::body::Body;
use axum::extract::ws::{Message, WebSocket, WebSocketUpgrade};
use axum::extract::{ConnectInfo, DefaultBodyLimit, Multipart, Path as AxumPath, Query, State};
use axum::http::{header, StatusCode};
use axum::middleware::{self, Next};
use axum::response::{Html, IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use futures_util::{SinkExt, StreamExt};
use mesh_core::identity::now_ms;
use mesh_core::MeshNode;
use mesh_proto::is_allowed_local_ip;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, VecDeque};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, SocketAddrV4};
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, UNIX_EPOCH};
use tokio::fs::File;
use tokio::io::AsyncWriteExt;
use tokio::sync::{mpsc, oneshot};
use tokio::task::JoinHandle;
use tokio_util::io::ReaderStream;

const MESHVERSE_HTML: &str = include_str!("meshverse.html");
const LOCALMESH_UI_HTML: &str = include_str!("localmesh_ui.html");
const MAX_CHAT_HISTORY: usize = 200;
const MAX_CANVAS_STROKES: usize = 2000;
pub const DEFAULT_HTTPS_PORT: u16 = 7443;

const ADJECTIVES: &[&str] = &[
    "Cyber", "Neon", "Zero", "Ghost", "Nova", "Solar", "Pulse", "Byte", "Frost", "Turbo",
];
const NOUNS: &[&str] = &[
    "Fox", "Lynx", "Wolf", "Hawk", "Kite", "Node", "Core", "Wave", "Drift", "Spark",
];

#[derive(Clone)]
struct PeerEntry {
    id: String,
    nick: String,
    ip: String,
    voice: bool,
    tx: mpsc::UnboundedSender<String>,
}

static APP_APK_PATH: OnceLock<Mutex<Option<PathBuf>>> = OnceLock::new();

fn app_apk_slot() -> &'static Mutex<Option<PathBuf>> {
    APP_APK_PATH.get_or_init(|| Mutex::new(None))
}

/// Validates an APK path provided via `RouterConfigJson.app_apk_path`.
/// Rejects null bytes, `..` traversal components, non-`.apk` extensions, and missing files.
pub fn validate_app_apk_path(raw: &str) -> Result<PathBuf> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.contains('\0') {
        return Err(anyhow!("empty or invalid APK path"));
    }
    let path = PathBuf::from(trimmed);
    if path.components().any(|c| matches!(c, Component::ParentDir)) {
        return Err(anyhow!("APK path cannot contain parent traversal"));
    }
    let is_apk = path
        .extension()
        .and_then(|e| e.to_str())
        .map(|e| e.eq_ignore_ascii_case("apk"))
        .unwrap_or(false);
    if !is_apk {
        return Err(anyhow!("app_apk_path must end with .apk"));
    }
    if !path.is_file() {
        return Err(anyhow!("APK file does not exist"));
    }
    Ok(path)
}

pub fn set_app_apk_path(raw: Option<&str>) {
    let validated = raw
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .and_then(|s| validate_app_apk_path(s).ok());
    if let Ok(mut slot) = app_apk_slot().lock() {
        *slot = validated;
    }
}

fn current_app_apk_path() -> Option<PathBuf> {
    app_apk_slot()
        .lock()
        .ok()
        .and_then(|g| g.clone())
        .filter(|p| p.is_file())
}

pub struct VerseState {
    pub web_port: u16,
    pub https_port: u16,
    pub airdrop_dir: PathBuf,
    next_id: AtomicU64,
    peers: Mutex<HashMap<String, PeerEntry>>,
    chat_history: Mutex<VecDeque<serde_json::Value>>,
    strokes: Mutex<VecDeque<serde_json::Value>>,
}

impl VerseState {
    pub fn new(receive_dir: &Path, web_port: u16, https_port: u16) -> Arc<Self> {
        let airdrop_dir = receive_dir.join("airdrop");
        let _ = std::fs::create_dir_all(&airdrop_dir);
        Arc::new(Self {
            web_port,
            https_port,
            airdrop_dir,
            next_id: AtomicU64::new(1),
            peers: Mutex::new(HashMap::new()),
            chat_history: Mutex::new(VecDeque::with_capacity(MAX_CHAT_HISTORY)),
            strokes: Mutex::new(VecDeque::with_capacity(MAX_CANVAS_STROKES)),
        })
    }

    fn alloc_peer(&self, ip: String, tx: mpsc::UnboundedSender<String>) -> (String, String) {
        let seq = self.next_id.fetch_add(1, Ordering::Relaxed);
        let id = format!("p{seq}");
        let ts = now_ms();
        let adj = ADJECTIVES[((seq as usize) + (ts as usize)) % ADJECTIVES.len()];
        let noun = NOUNS[((seq as usize) * 3 + (ts as usize / 7)) % NOUNS.len()];
        let num = ((seq * 17 + (ts % 97)) % 90) + 10;
        let nick = format!("{adj}{noun}-{num}");
        if let Ok(mut map) = self.peers.lock() {
            map.insert(
                id.clone(),
                PeerEntry {
                    id: id.clone(),
                    nick: nick.clone(),
                    ip,
                    voice: false,
                    tx,
                },
            );
        }
        (id, nick)
    }

    pub fn online_clients(&self) -> Vec<(String, String)> {
        let Ok(map) = self.peers.lock() else {
            return Vec::new();
        };
        let mut items: Vec<_> = map.values().collect();
        items.sort_by(|a, b| a.id.cmp(&b.id));
        items
            .into_iter()
            .map(|p| (p.nick.clone(), p.ip.clone()))
            .collect()
    }

    fn remove_peer(&self, id: &str) {
        if let Ok(mut map) = self.peers.lock() {
            map.remove(id);
        }
    }

    fn set_nick(&self, id: &str, raw_nick: &str) -> Option<String> {
        let clean: String = raw_nick
            .chars()
            .filter(|c| !c.is_control())
            .collect::<String>()
            .trim()
            .chars()
            .take(24)
            .collect();
        if clean.is_empty() {
            return None;
        }
        if let Ok(mut map) = self.peers.lock() {
            if let Some(p) = map.get_mut(id) {
                p.nick = clean.clone();
                return Some(clean);
            }
        }
        None
    }

    fn set_voice(&self, id: &str, joined: bool) {
        if let Ok(mut map) = self.peers.lock() {
            if let Some(p) = map.get_mut(id) {
                p.voice = joined;
            }
        }
    }

    fn peer_nick(&self, id: &str) -> String {
        self.peers
            .lock()
            .ok()
            .and_then(|m| m.get(id).map(|p| p.nick.clone()))
            .unwrap_or_else(|| "Anon".to_string())
    }

    fn peers_json(&self) -> Vec<serde_json::Value> {
        let Ok(map) = self.peers.lock() else {
            return Vec::new();
        };
        let mut items: Vec<_> = map.values().collect();
        items.sort_by(|a, b| a.id.cmp(&b.id));
        items
            .into_iter()
            .map(|p| {
                serde_json::json!({
                    "id": p.id,
                    "nick": p.nick,
                    "voice": p.voice,
                })
            })
            .collect()
    }

    pub fn online_count(&self) -> usize {
        self.peers.lock().map(|m| m.len()).unwrap_or(0)
    }

    fn broadcast(&self, payload: &serde_json::Value) {
        let Ok(text) = serde_json::to_string(payload) else {
            return;
        };
        if let Ok(map) = self.peers.lock() {
            for p in map.values() {
                let _ = p.tx.send(text.clone());
            }
        }
    }

    fn send_to(&self, target_id: &str, payload: &serde_json::Value) {
        let Ok(text) = serde_json::to_string(payload) else {
            return;
        };
        if let Ok(map) = self.peers.lock() {
            if let Some(p) = map.get(target_id) {
                let _ = p.tx.send(text);
            }
        }
    }

    fn push_history(&self, item: serde_json::Value) {
        if let Ok(mut h) = self.chat_history.lock() {
            if h.len() >= MAX_CHAT_HISTORY {
                h.pop_front();
            }
            h.push_back(item);
        }
    }

    fn history_snapshot(&self) -> Vec<serde_json::Value> {
        self.chat_history
            .lock()
            .map(|h| h.iter().cloned().collect())
            .unwrap_or_default()
    }

    fn push_stroke(&self, seg: serde_json::Value) {
        if let Ok(mut s) = self.strokes.lock() {
            if s.len() >= MAX_CANVAS_STROKES {
                s.pop_front();
            }
            s.push_back(seg);
        }
    }

    fn clear_strokes(&self) {
        if let Ok(mut s) = self.strokes.lock() {
            s.clear();
        }
    }

    fn strokes_snapshot(&self) -> Vec<serde_json::Value> {
        self.strokes
            .lock()
            .map(|s| s.iter().cloned().collect())
            .unwrap_or_default()
    }
}

#[derive(Serialize)]
struct DropFileInfo {
    name: String,
    size: u64,
    blake3: String,
    is_image: bool,
    url: String,
    modified_ms: u64,
}

#[derive(Deserialize)]
struct DropDownloadQuery {
    dl: Option<String>,
}

/// Strictly validates an AirDrop filename to block path traversal (`..`, `/`, `\`, null, control).
pub fn sanitize_airdrop_filename(raw: &str) -> Result<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.len() > 200 {
        return Err(anyhow!("invalid filename length"));
    }
    if trimmed == "." || trimmed == ".." || trimmed.starts_with('.') {
        return Err(anyhow!("hidden or relative filename rejected"));
    }
    if trimmed.contains('/')
        || trimmed.contains('\\')
        || trimmed.contains('\0')
        || trimmed.contains(':')
        || trimmed.contains("..")
    {
        return Err(anyhow!("path traversal characters rejected"));
    }
    if trimmed.chars().any(|c| c.is_control()) {
        return Err(anyhow!("control characters rejected"));
    }
    Ok(trimmed.to_string())
}

fn is_safe_inline_image(filename: &str) -> Option<&'static str> {
    let ext = Path::new(filename)
        .extension()
        .and_then(|s| s.to_str())
        .map(|s| s.to_ascii_lowercase())?;
    // NOTE: SVG is intentionally excluded from inline serving to prevent embedded XSS scripts.
    match ext.as_str() {
        "png" => Some("image/png"),
        "jpg" | "jpeg" => Some("image/jpeg"),
        "gif" => Some("image/gif"),
        "webp" => Some("image/webp"),
        _ => None,
    }
}

fn percent_encode_path_segment(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

/// Builds the unified router:
/// - `GET /` -> MeshVerse offline mini-internet SPA
/// - `GET /mesh` -> Original LocalMesh console with a quick switch bar back to `/`
/// - `GET /ws/verse` -> Real-time chat + collaborative canvas + LAN WebRTC signaling
/// - `POST /api/verse/drop`, `GET /api/verse/drops`, `GET /api/verse/drop/{name}` -> AirDrop Wall
/// - `GET /api/verse/info` -> MeshVerse status + preferred hotspot IP + mDNS hosts
/// - Fallback -> `mesh_daemon::web::build_router` (100% of LocalMesh `/api/*` endpoints preserved!)
pub fn build_unified_router(node: Arc<MeshNode>, verse: Arc<VerseState>) -> Router {
    let mesh_router = mesh_daemon::web::build_router(mesh_daemon::web::WebState {
        node,
        web_port: verse.web_port,
    });

    let drop_upload = Router::new()
        .route("/api/verse/drop", post(handle_drop_upload))
        .layer(DefaultBodyLimit::disable());

    Router::new()
        .route("/", get(handle_verse_index))
        .route("/mesh", get(handle_mesh_console))
        .route("/ws/verse", get(handle_verse_ws))
        .route("/api/verse/info", get(handle_verse_info))
        .route("/api/verse/drops", get(handle_drop_list))
        .route("/api/verse/drop/{name}", get(handle_drop_download))
        .route("/api/verse/app.apk", get(handle_app_apk))
        .merge(drop_upload)
        .layer(middleware::from_fn(local_only_guard))
        .with_state(verse)
        .fallback_service(mesh_router)
}

async fn local_only_guard(
    ConnectInfo(addr): ConnectInfo<SocketAddr>,
    req: axum::extract::Request,
    next: Next,
) -> Response {
    if !is_allowed_local_ip(addr.ip()) {
        return (
            StatusCode::FORBIDDEN,
            "MeshVerse only accepts local/LAN connections",
        )
            .into_response();
    }
    next.run(req).await
}

async fn handle_verse_index() -> Html<&'static str> {
    Html(MESHVERSE_HTML)
}

async fn handle_mesh_console() -> Html<String> {
    let banner = "<div style=\"position:sticky;top:0;z-index:9999;display:flex;align-items:center;justify-content:space-between;padding:8px 14px;background:#070C17;border-bottom:1px solid #1E2E4E;font-family:system-ui,sans-serif;font-size:13px;color:#E6EEF9\">\
        <span>📡 LocalMesh 加密控制台</span>\
        <a href=\"/\" style=\"padding:4px 10px;border-radius:999px;background:rgba(0,229,255,.15);border:1px solid rgba(0,229,255,.45);color:#00E5FF;text-decoration:none;font-weight:700\">← 返回 MeshVerse 迷你互联网</a>\
        </div>";
    let html = if let Some(idx) = LOCALMESH_UI_HTML.find("<body>") {
        let mut s = String::with_capacity(LOCALMESH_UI_HTML.len() + banner.len());
        s.push_str(&LOCALMESH_UI_HTML[..idx + 6]);
        s.push_str(banner);
        s.push_str(&LOCALMESH_UI_HTML[idx + 6..]);
        s
    } else {
        format!("{banner}{LOCALMESH_UI_HTML}")
    };
    Html(html)
}

async fn handle_verse_info(State(verse): State<Arc<VerseState>>) -> Json<serde_json::Value> {
    let ifaces = list_lan_ifaces();
    let preferred_ip = pick_best_mdns_ipv4(&ifaces, None)
        .map(|ip| ip.to_string())
        .unwrap_or_else(|| "127.0.0.1".to_string());
    let lan_ip_strs = ordered_lan_ips();

    Json(serde_json::json!({
        "ok": true,
        "online_count": verse.online_count(),
        "web_port": verse.web_port,
        "https_port": verse.https_port,
        "preferred_ip": preferred_ip,
        "lan_ips": lan_ip_strs,
        "mdns_hosts": ["mesh.local", "lm.local"],
        "apk_available": current_app_apk_path().is_some(),
    }))
}

async fn handle_app_apk() -> Result<Response, (StatusCode, String)> {
    let Some(path) = current_app_apk_path() else {
        return Err((StatusCode::NOT_FOUND, "APK sharing not configured".into()));
    };
    let file = File::open(&path)
        .await
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;
    let file_len = file
        .metadata()
        .await
        .map(|m| m.len())
        .unwrap_or(0);
    let stream = ReaderStream::new(file);
    let body = Body::from_stream(stream);
    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, "application/vnd.android.package-archive")
        .header(
            header::CONTENT_DISPOSITION,
            "attachment; filename=\"LocalMeshRouter.apk\"",
        )
        .header(header::CONTENT_LENGTH, file_len.to_string())
        .header(header::X_CONTENT_TYPE_OPTIONS, "nosniff")
        .body(body)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))
}

async fn handle_verse_ws(
    ConnectInfo(addr): ConnectInfo<SocketAddr>,
    ws: WebSocketUpgrade,
    State(verse): State<Arc<VerseState>>,
) -> impl IntoResponse {
    let peer_ip = match addr.ip() {
        IpAddr::V6(v6) => v6.to_ipv4_mapped().map(IpAddr::V4).unwrap_or(IpAddr::V6(v6)),
        v4 => v4,
    }
    .to_string();
    ws.on_upgrade(move |socket| run_ws_session(socket, verse, peer_ip))
}

async fn run_ws_session(socket: WebSocket, verse: Arc<VerseState>, peer_ip: String) {
    let (mut ws_tx, mut ws_rx) = socket.split();
    let (tx, mut rx) = mpsc::unbounded_channel::<String>();
    let (my_id, my_nick) = verse.alloc_peer(peer_ip, tx);

    let welcome = serde_json::json!({
        "type": "welcome",
        "id": my_id,
        "nick": my_nick,
        "web_port": verse.web_port,
        "https_port": verse.https_port,
        "peers": verse.peers_json(),
        "history": verse.history_snapshot(),
        "strokes": verse.strokes_snapshot(),
    });
    if let Ok(text) = serde_json::to_string(&welcome) {
        let _ = ws_tx.send(Message::Text(text.into())).await;
    }

    verse.broadcast(&serde_json::json!({
        "type": "peers",
        "peers": verse.peers_json(),
    }));

    let writer_task = tokio::spawn(async move {
        while let Some(msg) = rx.recv().await {
            if ws_tx.send(Message::Text(msg.into())).await.is_err() {
                break;
            }
        }
    });

    while let Some(Ok(frame)) = ws_rx.next().await {
        match frame {
            Message::Text(txt) => {
                let Ok(mut val) = serde_json::from_str::<serde_json::Value>(&txt) else {
                    continue;
                };
                let mtype = val.get("type").and_then(|v| v.as_str()).unwrap_or("");
                match mtype {
                    "nick" => {
                        if let Some(raw) = val.get("nick").and_then(|v| v.as_str()) {
                            if verse.set_nick(&my_id, raw).is_some() {
                                verse.broadcast(&serde_json::json!({
                                    "type": "peers",
                                    "peers": verse.peers_json(),
                                }));
                            }
                        }
                    }
                    "chat" => {
                        let text = val
                            .get("text")
                            .and_then(|v| v.as_str())
                            .unwrap_or("")
                            .trim()
                            .chars()
                            .take(2000)
                            .collect::<String>();
                        if !text.is_empty() {
                            let chat = serde_json::json!({
                                "type": "chat",
                                "from": my_id,
                                "nick": verse.peer_nick(&my_id),
                                "text": text,
                                "ts": now_ms(),
                            });
                            verse.push_history(chat.clone());
                            verse.broadcast(&chat);
                        }
                    }
                    "draw" => {
                        if val.get("x1").and_then(|v| v.as_f64()).is_some()
                            && val.get("y1").and_then(|v| v.as_f64()).is_some()
                            && val.get("x2").and_then(|v| v.as_f64()).is_some()
                            && val.get("y2").and_then(|v| v.as_f64()).is_some()
                        {
                            verse.push_stroke(val.clone());
                            verse.broadcast(&val);
                        }
                    }
                    "clear_canvas" => {
                        verse.clear_strokes();
                        verse.broadcast(&serde_json::json!({ "type": "clear_canvas" }));
                    }
                    "voice_join" => {
                        verse.set_voice(&my_id, true);
                        verse.broadcast(&serde_json::json!({
                            "type": "peers",
                            "peers": verse.peers_json(),
                        }));
                    }
                    "voice_leave" => {
                        verse.set_voice(&my_id, false);
                        verse.broadcast(&serde_json::json!({
                            "type": "peers",
                            "peers": verse.peers_json(),
                        }));
                    }
                    "rtc_offer" | "rtc_answer" | "rtc_ice" => {
                        let target = val
                            .get("to")
                            .and_then(|v| v.as_str())
                            .unwrap_or("")
                            .to_string();
                        if !target.is_empty() {
                            if let Some(obj) = val.as_object_mut() {
                                obj.insert("from".to_string(), serde_json::json!(my_id));
                            }
                            verse.send_to(&target, &val);
                        }
                    }
                    _ => {}
                }
            }
            Message::Close(_) => break,
            _ => {}
        }
    }

    verse.remove_peer(&my_id);
    writer_task.abort();
    verse.broadcast(&serde_json::json!({
        "type": "peers",
        "peers": verse.peers_json(),
    }));
}

async fn handle_drop_upload(
    State(verse): State<Arc<VerseState>>,
    mut multipart: Multipart,
) -> Result<Json<serde_json::Value>, (StatusCode, String)> {
    tokio::fs::create_dir_all(&verse.airdrop_dir)
        .await
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;

    let mut uploaded = Vec::new();
    while let Some(mut field) = multipart
        .next_field()
        .await
        .map_err(|e| (StatusCode::BAD_REQUEST, format!("multipart error: {e}")))?
    {
        let raw_name = field
            .file_name()
            .map(|s| s.to_string())
            .unwrap_or_else(|| format!("drop-{}.bin", now_ms()));
        let safe_name = sanitize_airdrop_filename(&raw_name)
            .map_err(|e| (StatusCode::BAD_REQUEST, e.to_string()))?;

        let dest = verse.airdrop_dir.join(&safe_name);
        if dest.parent() != Some(verse.airdrop_dir.as_path()) {
            return Err((StatusCode::BAD_REQUEST, "invalid destination path".into()));
        }
        let tmp = verse.airdrop_dir.join(format!(".{safe_name}.{}.part", now_ms()));
        let mut out = File::create(&tmp)
            .await
            .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;
        let mut hasher = blake3::Hasher::new();
        let mut size = 0u64;

        while let Some(chunk) = field
            .chunk()
            .await
            .map_err(|e| (StatusCode::BAD_REQUEST, format!("upload stream error: {e}")))?
        {
            out.write_all(&chunk)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;
            hasher.update(&chunk);
            size += chunk.len() as u64;
        }
        out.flush()
            .await
            .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;
        drop(out);

        tokio::fs::rename(&tmp, &dest)
            .await
            .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;

        let info = DropFileInfo {
            url: format!("/api/verse/drop/{}", percent_encode_path_segment(&safe_name)),
            is_image: is_safe_inline_image(&safe_name).is_some(),
            name: safe_name,
            size,
            blake3: hasher.finalize().to_hex().to_string(),
            modified_ms: now_ms(),
        };

        let event = serde_json::json!({
            "type": "drop",
            "ts": info.modified_ms,
            "file": info,
        });
        verse.push_history(event.clone());
        verse.broadcast(&event);
        uploaded.push(info);
    }

    Ok(Json(serde_json::json!({ "ok": true, "files": uploaded })))
}

async fn handle_drop_list(State(verse): State<Arc<VerseState>>) -> Json<serde_json::Value> {
    let mut files = Vec::new();
    if let Ok(mut rd) = tokio::fs::read_dir(&verse.airdrop_dir).await {
        while let Ok(Some(entry)) = rd.next_entry().await {
            let fname = entry.file_name().to_string_lossy().to_string();
            if sanitize_airdrop_filename(&fname).is_err() {
                continue;
            }
            let Ok(meta) = entry.metadata().await else {
                continue;
            };
            if !meta.is_file() {
                continue;
            }
            let modified_ms = meta
                .modified()
                .ok()
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as u64)
                .unwrap_or(0);
            files.push(DropFileInfo {
                url: format!("/api/verse/drop/{}", percent_encode_path_segment(&fname)),
                is_image: is_safe_inline_image(&fname).is_some(),
                name: fname,
                size: meta.len(),
                blake3: String::new(),
                modified_ms,
            });
        }
    }
    files.sort_by(|a, b| b.modified_ms.cmp(&a.modified_ms));
    Json(serde_json::json!({ "ok": true, "files": files }))
}

async fn handle_drop_download(
    State(verse): State<Arc<VerseState>>,
    AxumPath(raw_name): AxumPath<String>,
    Query(query): Query<DropDownloadQuery>,
) -> Result<Response, (StatusCode, String)> {
    let safe_name = sanitize_airdrop_filename(&raw_name)
        .map_err(|e| (StatusCode::BAD_REQUEST, e.to_string()))?;
    let target = verse.airdrop_dir.join(&safe_name);
    if target.parent() != Some(verse.airdrop_dir.as_path()) || !target.is_file() {
        return Err((StatusCode::NOT_FOUND, "file not found".into()));
    }
    let file = File::open(&target)
        .await
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))?;
    let file_len = file
        .metadata()
        .await
        .map(|m| m.len())
        .unwrap_or(0);
    let stream = ReaderStream::new(file);
    let body = Body::from_stream(stream);
    let force_dl = query.dl.as_deref() == Some("1");

    let mut builder = Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_LENGTH, file_len.to_string())
        .header(header::X_CONTENT_TYPE_OPTIONS, "nosniff");

    if !force_dl {
        if let Some(mime) = is_safe_inline_image(&safe_name) {
            builder = builder.header(header::CONTENT_TYPE, mime);
            return builder
                .body(body)
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()));
        }
    }
    let disp = format!("attachment; filename=\"{}\"", safe_name.replace('"', "_"));
    builder
        .header(header::CONTENT_TYPE, "application/octet-stream")
        .header(header::CONTENT_DISPOSITION, disp)
        .body(body)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()))
}

/// Starts a lightweight self-signed HTTPS mirror serving the exact same unified Axum Router
/// (including `wss://.../ws/verse`) so LAN browsers can unlock WebRTC microphone access.
pub async fn try_start_https_mirror(
    app: Router,
    port: u16,
) -> Option<(u16, oneshot::Sender<()>, JoinHandle<()>)> {
    let bind_addr = SocketAddr::V4(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, port));
    let listener = match tokio::net::TcpListener::bind(bind_addr).await {
        Ok(l) => l,
        Err(e) => {
            tracing::warn!("HTTPS mirror port {port} unavailable (graceful fallback): {e}");
            return None;
        }
    };
    let actual_port = listener.local_addr().ok()?.port();

    let mut sans = vec![
        "localhost".to_string(),
        "mesh.local".to_string(),
        "lm.local".to_string(),
        "127.0.0.1".to_string(),
    ];
    for ip in ordered_lan_ips() {
        sans.push(ip);
    }

    let certified = match rcgen::generate_simple_self_signed(sans) {
        Ok(c) => c,
        Err(e) => {
            tracing::warn!("failed to generate self-signed cert for HTTPS mirror: {e}");
            return None;
        }
    };
    let cert_der = rustls::pki_types::CertificateDer::from(certified.cert.der().to_vec());
    let key_der = rustls::pki_types::PrivateKeyDer::try_from(certified.key_pair.serialize_der())
        .map_err(|e| tracing::warn!("invalid generated key DER: {e}"))
        .ok()?;

    #[allow(deprecated)]
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let mut tls_cfg = rustls::ServerConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .ok()?
        .with_no_client_auth()
        .with_single_cert(vec![cert_der], key_der)
        .ok()?;
    tls_cfg.alpn_protocols = vec![b"http/1.1".to_vec()];
    let acceptor = tokio_rustls::TlsAcceptor::from(Arc::new(tls_cfg));

    let (tx, mut rx) = oneshot::channel::<()>();
    let handle = tokio::spawn(async move {
        tracing::info!("MeshVerse HTTPS mirror listening on https://0.0.0.0:{actual_port}");
        loop {
            tokio::select! {
                _ = &mut rx => break,
                accepted = listener.accept() => {
                    let Ok((tcp, peer_addr)) = accepted else {
                        continue;
                    };
                    let acc = acceptor.clone();
                    let router = app.clone();
                    tokio::spawn(async move {
                        let Ok(tls_stream) = tokio::time::timeout(
                            Duration::from_secs(5),
                            acc.accept(tcp),
                        ).await.unwrap_or(Err(std::io::Error::new(std::io::ErrorKind::TimedOut, "tls timeout"))) else {
                            return;
                        };
                        let io = hyper_util::rt::TokioIo::new(tls_stream);
                        let svc = hyper_util::service::TowerToHyperService::new(
                            tower::service_fn(move |mut req: axum::http::Request<hyper::body::Incoming>| {
                                let mut r = router.clone();
                                req.extensions_mut().insert(ConnectInfo(peer_addr));
                                async move {
                                    use tower::Service;
                                    r.call(req).await
                                }
                            })
                        );
                        let _ = hyper_util::server::conn::auto::Builder::new(
                            hyper_util::rt::TokioExecutor::new(),
                        )
                        .serve_connection_with_upgrades(io, svc)
                        .await;
                    });
                }
            }
        }
    });

    Some((actual_port, tx, handle))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn verse_state_broadcasts_chat_canvas_and_direct_rtc_signaling() {
        let dir = tempfile::TempDir::new().unwrap();
        let state = VerseState::new(dir.path(), 7788, 7443);
        let (tx1, mut rx1) = mpsc::unbounded_channel();
        let (tx2, mut rx2) = mpsc::unbounded_channel();
        let (id1, _) = state.alloc_peer("10.42.0.10".into(), tx1);
        let (id2, _) = state.alloc_peer("10.42.0.11".into(), tx2);
        assert_eq!(state.online_count(), 2);
        assert_eq!(state.online_clients().len(), 2);

        // APK validator rejects non-.apk and traversal paths
        let fake_txt = dir.path().join("secret.txt");
        std::fs::write(&fake_txt, b"nope").unwrap();
        assert!(validate_app_apk_path(fake_txt.to_str().unwrap()).is_err());
        assert!(validate_app_apk_path("/tmp/../foo.apk").is_err());
        let fake_apk = dir.path().join("app.apk");
        std::fs::write(&fake_apk, b"PK\x03\x04").unwrap();
        assert!(validate_app_apk_path(fake_apk.to_str().unwrap()).is_ok());

        // Broadcast chat & stroke reach both peers
        let chat = serde_json::json!({ "type": "chat", "from": id1, "text": "hello lan" });
        state.push_history(chat.clone());
        state.broadcast(&chat);
        assert!(rx1.try_recv().unwrap().contains("hello lan"));
        assert!(rx2.try_recv().unwrap().contains("hello lan"));

        let stroke = serde_json::json!({ "type": "draw", "x1": 0.1, "y1": 0.2, "x2": 0.3, "y2": 0.4 });
        state.push_stroke(stroke.clone());
        state.broadcast(&stroke);
        assert_eq!(state.strokes_snapshot().len(), 1);
        assert!(rx1.try_recv().unwrap().contains("draw"));
        assert!(rx2.try_recv().unwrap().contains("draw"));

        // Directed WebRTC offer ONLY goes to target peer id2
        let offer = serde_json::json!({ "type": "rtc_offer", "from": id1, "to": id2, "payload": { "sdp": "v=0" } });
        state.send_to(&id2, &offer);
        assert!(rx2.try_recv().unwrap().contains("rtc_offer"));
        assert!(rx1.try_recv().is_err(), "rtc_offer must not leak to sender");

        // SVG must NOT be served inline (XSS prevention)
        assert!(is_safe_inline_image("evil.svg").is_none());
        assert_eq!(is_safe_inline_image("photo.PNG"), Some("image/png"));
    }
}
