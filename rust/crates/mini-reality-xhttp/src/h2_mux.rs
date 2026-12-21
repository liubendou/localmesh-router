use crate::vless::{encode_vless_request, VlessRespStripper, VlessTarget};
use std::collections::HashMap;
use std::io::{self, Read, Write};
use std::net::{Shutdown, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{mpsc, Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

const H2_PREFACE: &[u8] = b"PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n";

const FRAME_DATA: u8 = 0x00;
const FRAME_HEADERS: u8 = 0x01;
const FRAME_RST_STREAM: u8 = 0x03;
const FRAME_SETTINGS: u8 = 0x04;
const FRAME_PING: u8 = 0x06;
const FRAME_GOAWAY: u8 = 0x07;
const FRAME_WINDOW_UPDATE: u8 = 0x08;

const FLAG_END_STREAM: u8 = 0x01;
const FLAG_ACK: u8 = 0x01;
const FLAG_END_HEADERS: u8 = 0x04;
const FLAG_PADDED: u8 = 0x08;

/// 16,384 (TLS 1.3 record max) - 9 (H2 frame header) so a full frame fits in ONE TLS record.
const MAX_DATA_CHUNK: usize = 16_375;
/// Buffered DATA frames per stream before cancelling a slow consumer (512 * 16 KiB = ~8 MiB burst headroom).
const STREAM_CHANNEL_DEPTH: usize = 512;
/// Per-stream H2 receive window (4 MiB) for high-BDP WAN links.
const INITIAL_STREAM_WINDOW: u32 = 4 * 1024 * 1024;
/// Connection-level initial receive window increment (16 MiB on top of default 65535).
const INITIAL_CONN_WINDOW_INC: u32 = 16 * 1024 * 1024;
/// Coalesced WINDOW_UPDATE thresholds (50% / 25% of receive window).
const STREAM_WINDOW_UPDATE_THRESHOLD: u32 = 2 * 1024 * 1024;
const CONN_WINDOW_UPDATE_THRESHOLD: u32 = 4 * 1024 * 1024;

const DEFAULT_PING_INTERVAL: Duration = Duration::from_secs(20);
const DEFAULT_PING_TIMEOUT: Duration = Duration::from_secs(10);

#[derive(Debug, Clone)]
pub struct XhttpConfig {
    pub host: String,
    pub path: String,
    pub uuid: [u8; 16],
}

enum StreamEvent {
    Data { bytes: Vec<u8>, eof: bool },
    Eof,
    Reset(u32),
}

struct SharedState<W: Write + Send + 'static> {
    writer: Mutex<W>,
    streams: Mutex<HashMap<u32, mpsc::SyncSender<StreamEvent>>>,
    shutdown_tcp: Mutex<Option<TcpStream>>,
    alive: AtomicBool,
    next_stream_id: AtomicU32,
    conn_pending_window: AtomicU32,
    start_instant: Instant,
    last_rx_ms: AtomicU64,
    ping_seq: AtomicU64,
    cfg: XhttpConfig,
}

impl<W: Write + Send + 'static> SharedState<W> {
    fn now_ms(&self) -> u64 {
        self.start_instant.elapsed().as_millis() as u64
    }

    fn mark_rx(&self) {
        self.last_rx_ms.store(self.now_ms(), Ordering::Release);
    }

    fn send_frame(&self, ftype: u8, flags: u8, stream_id: u32, payload: &[u8]) -> io::Result<()> {
        if !self.alive.load(Ordering::Relaxed) {
            return Err(io::Error::new(
                io::ErrorKind::BrokenPipe,
                "H2 tunnel is closed",
            ));
        }
        let mut guard = self
            .writer
            .lock()
            .map_err(|_| io::Error::new(io::ErrorKind::Other, "writer lock poisoned"))?;
        write_h2_frame(&mut *guard, ftype, flags, stream_id, payload)?;
        guard.flush()
    }

    fn send_window_update(&self, stream_id: u32, increment: u32) {
        if increment == 0 {
            return;
        }
        let payload = (increment & 0x7fff_ffff).to_be_bytes();
        let _ = self.send_frame(FRAME_WINDOW_UPDATE, 0, stream_id, &payload);
    }

    fn credit_conn_window(&self, consumed: u32) {
        if consumed == 0 {
            return;
        }
        let prev = self.conn_pending_window.fetch_add(consumed, Ordering::Relaxed);
        if prev.saturating_add(consumed) >= CONN_WINDOW_UPDATE_THRESHOLD {
            let inc = self.conn_pending_window.swap(0, Ordering::AcqRel);
            if inc > 0 {
                self.send_window_update(0, inc);
            }
        }
    }

    fn close_all_streams(&self) {
        self.alive.store(false, Ordering::SeqCst);
        if let Ok(mut map) = self.streams.lock() {
            map.clear();
        }
        if let Ok(mut sock_opt) = self.shutdown_tcp.lock() {
            if let Some(sock) = sock_opt.take() {
                let _ = sock.shutdown(Shutdown::Both);
            }
        }
    }
}

/// Multiplexed HTTP/2 XHTTP (stream-one) client running over ONE persistent REALITY TLS connection.
pub struct H2XhttpClient<W: Write + Send + 'static> {
    shared: Arc<SharedState<W>>,
}

impl<W: Write + Send + 'static> Clone for H2XhttpClient<W> {
    fn clone(&self) -> Self {
        Self {
            shared: Arc::clone(&self.shared),
        }
    }
}

impl<W: Write + Send + 'static> H2XhttpClient<W> {
    pub fn start<R: Read + Send + 'static>(
        reader: R,
        writer: W,
        cfg: XhttpConfig,
    ) -> io::Result<Self> {
        Self::start_with_heartbeat(
            reader,
            writer,
            cfg,
            None,
            DEFAULT_PING_INTERVAL,
            DEFAULT_PING_TIMEOUT,
        )
    }

    pub fn start_with_heartbeat<R: Read + Send + 'static>(
        reader: R,
        mut writer: W,
        cfg: XhttpConfig,
        shutdown_tcp: Option<TcpStream>,
        ping_interval: Duration,
        ping_timeout: Duration,
    ) -> io::Result<Self> {
        // Send HTTP/2 connection preface + initial SETTINGS
        writer.write_all(H2_PREFACE)?;
        // HEADER_TABLE_SIZE=0, ENABLE_PUSH=0, INITIAL_WINDOW_SIZE=4 MiB, MAX_FRAME_SIZE=16384
        let mut settings = Vec::with_capacity(24);
        push_setting(&mut settings, 0x0001, 0);
        push_setting(&mut settings, 0x0002, 0);
        push_setting(&mut settings, 0x0004, INITIAL_STREAM_WINDOW);
        push_setting(&mut settings, 0x0005, 16_384);
        write_h2_frame(&mut writer, FRAME_SETTINGS, 0, 0, &settings)?;
        // Increase connection-level receive window by 16 MiB
        let conn_inc = INITIAL_CONN_WINDOW_INC.to_be_bytes();
        write_h2_frame(&mut writer, FRAME_WINDOW_UPDATE, 0, 0, &conn_inc)?;
        writer.flush()?;

        let shared = Arc::new(SharedState {
            writer: Mutex::new(writer),
            streams: Mutex::new(HashMap::new()),
            shutdown_tcp: Mutex::new(shutdown_tcp),
            alive: AtomicBool::new(true),
            next_stream_id: AtomicU32::new(1),
            conn_pending_window: AtomicU32::new(0),
            start_instant: Instant::now(),
            last_rx_ms: AtomicU64::new(0),
            ping_seq: AtomicU64::new(1),
            cfg,
        });

        let reader_shared = Arc::clone(&shared);
        thread::Builder::new()
            .name("h2-rx".into())
            .stack_size(131_072)
            .spawn(move || {
                run_reader_loop(reader, reader_shared);
            })?;

        if !ping_interval.is_zero() && !ping_timeout.is_zero() {
            let ping_shared = Arc::clone(&shared);
            thread::Builder::new()
                .name("h2-ping".into())
                .stack_size(131_072)
                .spawn(move || {
                    run_heartbeat_loop(ping_shared, ping_interval, ping_timeout);
                })?;
        }

        Ok(Self { shared })
    }

    pub fn is_alive(&self) -> bool {
        self.shared.alive.load(Ordering::Relaxed)
    }

    pub fn close(&self) {
        self.shared.close_all_streams();
    }

    /// Opens a new VLESS bidirectional stream multiplexed over this HTTP/2 connection.
    pub fn open_vless_stream(
        &self,
        target: &VlessTarget,
        initial_payload: &[u8],
    ) -> io::Result<H2VlessStream<W>> {
        if !self.is_alive() {
            return Err(io::Error::new(
                io::ErrorKind::BrokenPipe,
                "H2 tunnel is closed",
            ));
        }
        let stream_id = self.shared.next_stream_id.fetch_add(2, Ordering::SeqCst);
        let (tx, rx) = mpsc::sync_channel::<StreamEvent>(STREAM_CHANNEL_DEPTH);
        {
            let mut map = self
                .shared
                .streams
                .lock()
                .map_err(|_| io::Error::new(io::ErrorKind::Other, "streams lock poisoned"))?;
            map.insert(stream_id, tx);
        }

        // Encode HTTP/2 POST HEADERS for XHTTP stream-one
        let hpack_block = encode_xhttp_post_headers(&self.shared.cfg.host, &self.shared.cfg.path);
        let vless_first = encode_vless_request(&self.shared.cfg.uuid, target, initial_payload)?;

        // Send HEADERS + first DATA frame (with VLESS header) under the same lock for ordering
        let write_res = (|| -> io::Result<()> {
            let mut guard = self
                .shared
                .writer
                .lock()
                .map_err(|_| io::Error::new(io::ErrorKind::Other, "writer lock poisoned"))?;
            write_h2_frame(
                &mut *guard,
                FRAME_HEADERS,
                FLAG_END_HEADERS,
                stream_id,
                &hpack_block,
            )?;
            for chunk in vless_first.chunks(MAX_DATA_CHUNK) {
                write_h2_frame(&mut *guard, FRAME_DATA, 0, stream_id, chunk)?;
            }
            guard.flush()
        })();

        if let Err(e) = write_res {
            if let Ok(mut map) = self.shared.streams.lock() {
                map.remove(&stream_id);
            }
            return Err(e);
        }

        Ok(H2VlessStream {
            shared: Arc::clone(&self.shared),
            stream_id,
            rx,
            stripper: VlessRespStripper::default(),
            pending: Vec::new(),
            pending_pos: 0,
            pending_window: 0,
            eof: false,
            write_closed: false,
        })
    }
}

pub struct H2VlessStream<W: Write + Send + 'static> {
    shared: Arc<SharedState<W>>,
    stream_id: u32,
    rx: mpsc::Receiver<StreamEvent>,
    stripper: VlessRespStripper,
    pending: Vec<u8>,
    pending_pos: usize,
    pending_window: u32,
    eof: bool,
    write_closed: bool,
}

impl<W: Write + Send + 'static> H2VlessStream<W> {
    pub fn close_write(&mut self) -> io::Result<()> {
        if !self.write_closed {
            self.write_closed = true;
            let _ = self
                .shared
                .send_frame(FRAME_DATA, FLAG_END_STREAM, self.stream_id, &[]);
        }
        Ok(())
    }

    /// Splits into independent reader & writer handles for full-duplex proxying.
    pub fn split(self) -> (H2VlessReader<W>, H2VlessWriter<W>) {
        let shared_r = Arc::clone(&self.shared);
        let shared_w = Arc::clone(&self.shared);
        let stream_id = self.stream_id;
        let r = H2VlessReader {
            shared: shared_r,
            stream_id,
            rx: self.rx,
            stripper: self.stripper,
            pending: self.pending,
            pending_pos: self.pending_pos,
            pending_window: self.pending_window,
            eof: self.eof,
        };
        let w = H2VlessWriter {
            shared: shared_w,
            stream_id,
            closed: self.write_closed,
        };
        (r, w)
    }
}

pub struct H2VlessReader<W: Write + Send + 'static> {
    shared: Arc<SharedState<W>>,
    stream_id: u32,
    rx: mpsc::Receiver<StreamEvent>,
    stripper: VlessRespStripper,
    pending: Vec<u8>,
    pending_pos: usize,
    pending_window: u32,
    eof: bool,
}

impl<W: Write + Send + 'static> Read for H2VlessReader<W> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        while self.pending_pos >= self.pending.len() {
            if self.eof {
                return Ok(0);
            }
            self.pending.clear();
            self.pending_pos = 0;
            match self.rx.recv() {
                Ok(StreamEvent::Data { bytes, eof }) => {
                    let raw_len = bytes.len() as u32;
                    // Coalesced WINDOW_UPDATE to eliminate per-frame lock contention.
                    self.shared.credit_conn_window(raw_len);
                    if !eof {
                        self.pending_window = self.pending_window.saturating_add(raw_len);
                        if self.pending_window >= STREAM_WINDOW_UPDATE_THRESHOLD {
                            let inc = self.pending_window;
                            self.pending_window = 0;
                            self.shared.send_window_update(self.stream_id, inc);
                        }
                    } else {
                        self.eof = true;
                    }
                    if self.stripper.is_done() {
                        // Zero-copy fast path once the 2-byte VLESS response header is stripped.
                        self.pending = bytes;
                    } else {
                        let clean = self.stripper.process(&bytes)?;
                        if !clean.is_empty() {
                            self.pending = clean;
                        }
                    }
                }
                Ok(StreamEvent::Eof) | Err(_) => {
                    self.eof = true;
                    return Ok(0);
                }
                Ok(StreamEvent::Reset(code)) => {
                    self.eof = true;
                    return Err(io::Error::new(
                        io::ErrorKind::ConnectionReset,
                        format!("H2 stream {} reset by peer (code={code})", self.stream_id),
                    ));
                }
            }
        }
        let avail = &self.pending[self.pending_pos..];
        let take = avail.len().min(buf.len());
        buf[..take].copy_from_slice(&avail[..take]);
        self.pending_pos += take;
        Ok(take)
    }
}

impl<W: Write + Send + 'static> Drop for H2VlessReader<W> {
    fn drop(&mut self) {
        if let Ok(mut map) = self.shared.streams.lock() {
            map.remove(&self.stream_id);
        }
    }
}

pub struct H2VlessWriter<W: Write + Send + 'static> {
    shared: Arc<SharedState<W>>,
    stream_id: u32,
    closed: bool,
}

impl<W: Write + Send + 'static> H2VlessWriter<W> {
    pub fn finish(&mut self) {
        if !self.closed {
            self.closed = true;
            let _ = self
                .shared
                .send_frame(FRAME_DATA, FLAG_END_STREAM, self.stream_id, &[]);
        }
    }
}

impl<W: Write + Send + 'static> Write for H2VlessWriter<W> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        if self.closed {
            return Err(io::Error::new(io::ErrorKind::BrokenPipe, "stream closed"));
        }
        if buf.is_empty() {
            return Ok(0);
        }
        let n = buf.len().min(MAX_DATA_CHUNK);
        self.shared
            .send_frame(FRAME_DATA, 0, self.stream_id, &buf[..n])?;
        Ok(n)
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

impl<W: Write + Send + 'static> Drop for H2VlessWriter<W> {
    fn drop(&mut self) {
        self.finish();
    }
}

fn sleep_while_alive<W: Write + Send + 'static>(shared: &SharedState<W>, dur: Duration) -> bool {
    let step = Duration::from_millis(50);
    let mut waited = Duration::ZERO;
    while waited < dur {
        if !shared.alive.load(Ordering::Acquire) {
            return false;
        }
        let chunk = (dur - waited).min(step);
        thread::sleep(chunk);
        waited += chunk;
    }
    shared.alive.load(Ordering::Acquire)
}

fn run_heartbeat_loop<W: Write + Send + 'static>(
    shared: Arc<SharedState<W>>,
    ping_interval: Duration,
    ping_timeout: Duration,
) {
    let timeout_ms = ping_timeout.as_millis() as u64;
    while sleep_while_alive(&shared, ping_interval) {
        let now_sent = shared.now_ms();
        let last_rx_before = shared.last_rx_ms.load(Ordering::Acquire);
        // If traffic arrived recently within ping_interval, still probe periodically to keep NAT warm.
        let nonce = shared.ping_seq.fetch_add(1, Ordering::Relaxed).to_be_bytes();
        if shared.send_frame(FRAME_PING, 0, 0, &nonce).is_err() {
            shared.close_all_streams();
            break;
        }
        if !sleep_while_alive(&shared, ping_timeout) {
            break;
        }
        let last_rx_after = shared.last_rx_ms.load(Ordering::Acquire);
        if last_rx_after <= last_rx_before && shared.now_ms().saturating_sub(now_sent) >= timeout_ms
        {
            shared.close_all_streams();
            break;
        }
    }
}

fn run_reader_loop<R: Read, W: Write + Send + 'static>(
    mut reader: R,
    shared: Arc<SharedState<W>>,
) {
    let mut hdr = [0u8; 9];
    loop {
        if reader.read_exact(&mut hdr).is_err() {
            break;
        }
        let len = ((hdr[0] as usize) << 16) | ((hdr[1] as usize) << 8) | (hdr[2] as usize);
        let ftype = hdr[3];
        let flags = hdr[4];
        let stream_id = u32::from_be_bytes([hdr[5], hdr[6], hdr[7], hdr[8]]) & 0x7fff_ffff;

        if len > 65_536 {
            break;
        }
        let mut payload = vec![0u8; len];
        if len > 0 && reader.read_exact(&mut payload).is_err() {
            break;
        }
        shared.mark_rx();

        match ftype {
            FRAME_SETTINGS => {
                if (flags & FLAG_ACK) == 0 {
                    let _ = shared.send_frame(FRAME_SETTINGS, FLAG_ACK, 0, &[]);
                }
            }
            FRAME_PING => {
                if (flags & FLAG_ACK) == 0 && payload.len() == 8 {
                    let _ = shared.send_frame(FRAME_PING, FLAG_ACK, 0, &payload);
                }
            }
            FRAME_GOAWAY => {
                break;
            }
            FRAME_RST_STREAM => {
                let err_code = if payload.len() >= 4 {
                    u32::from_be_bytes([payload[0], payload[1], payload[2], payload[3]])
                } else {
                    0
                };
                let tx_opt = shared
                    .streams
                    .lock()
                    .ok()
                    .and_then(|mut m| m.remove(&stream_id));
                if let Some(tx) = tx_opt {
                    let _ = tx.try_send(StreamEvent::Reset(err_code));
                }
            }
            FRAME_HEADERS => {
                if (flags & FLAG_END_STREAM) != 0 {
                    let tx_opt = shared
                        .streams
                        .lock()
                        .ok()
                        .and_then(|mut m| m.remove(&stream_id));
                    if let Some(tx) = tx_opt {
                        let _ = tx.try_send(StreamEvent::Eof);
                    }
                }
            }
            FRAME_DATA => {
                // Move payload directly when unpadded (zero-copy hot path).
                let data_vec = if (flags & FLAG_PADDED) != 0 {
                    if payload.is_empty() {
                        Vec::new()
                    } else {
                        let pad = payload[0] as usize;
                        if 1 + pad <= payload.len() {
                            payload[1..payload.len() - pad].to_vec()
                        } else {
                            Vec::new()
                        }
                    }
                } else {
                    payload
                };

                let end_stream = (flags & FLAG_END_STREAM) != 0;
                let data_len = data_vec.len() as u32;
                let tx_opt = shared.streams.lock().ok().and_then(|mut m| {
                    if end_stream {
                        m.remove(&stream_id)
                    } else {
                        m.get(&stream_id).cloned()
                    }
                });

                if let Some(tx) = tx_opt {
                    if data_len > 0 {
                        // Never block the shared H2 reader thread on a slow stream.
                        if tx
                            .try_send(StreamEvent::Data {
                                bytes: data_vec,
                                eof: end_stream,
                            })
                            .is_err()
                        {
                            if let Ok(mut m) = shared.streams.lock() {
                                m.remove(&stream_id);
                            }
                            shared.credit_conn_window(data_len);
                            let _ = shared.send_frame(
                                FRAME_RST_STREAM,
                                0,
                                stream_id,
                                &8u32.to_be_bytes(), // CANCEL
                            );
                        }
                    } else if end_stream {
                        let _ = tx.try_send(StreamEvent::Eof);
                    }
                } else if data_len > 0 {
                    shared.credit_conn_window(data_len);
                }
            }
            FRAME_WINDOW_UPDATE => {}
            _ => {}
        }
    }

    shared.close_all_streams();
}

/// Writes the 9-byte HTTP/2 header and payload in a SINGLE `write_all` call
/// so RealityWriter emits ONE TLS 1.3 record per frame instead of two.
fn write_h2_frame<W: Write>(
    w: &mut W,
    ftype: u8,
    flags: u8,
    stream_id: u32,
    payload: &[u8],
) -> io::Result<()> {
    let len = payload.len();
    let sid = stream_id & 0x7fff_ffff;
    let mut frame = Vec::with_capacity(9 + len);
    frame.extend_from_slice(&[
        ((len >> 16) & 0xff) as u8,
        ((len >> 8) & 0xff) as u8,
        (len & 0xff) as u8,
        ftype,
        flags,
        ((sid >> 24) & 0xff) as u8,
        ((sid >> 16) & 0xff) as u8,
        ((sid >> 8) & 0xff) as u8,
        (sid & 0xff) as u8,
    ]);
    if !payload.is_empty() {
        frame.extend_from_slice(payload);
    }
    w.write_all(&frame)
}

fn push_setting(buf: &mut Vec<u8>, id: u16, val: u32) {
    buf.extend_from_slice(&id.to_be_bytes());
    buf.extend_from_slice(&val.to_be_bytes());
}

/// Encodes HTTP/2 HEADERS block for XHTTP stream-one POST (RFC 7541, no dynamic table).
fn encode_xhttp_post_headers(host: &str, path: &str) -> Vec<u8> {
    let mut norm_path = if path.starts_with('/') {
        path.to_string()
    } else {
        format!("/{path}")
    };
    if !norm_path.ends_with('/') {
        norm_path.push('/');
    }

    let mut rnd = [0u8; 1];
    let _ = getrandom::getrandom(&mut rnd);
    let pad_len = 120 + (rnd[0] as usize % 120);
    let mut referer = String::with_capacity(32 + host.len() + norm_path.len() + pad_len);
    referer.push_str("https://");
    referer.push_str(host);
    referer.push_str(&norm_path);
    referer.push_str("?x_padding=");
    for _ in 0..pad_len {
        referer.push('X');
    }

    let mut out = Vec::with_capacity(256 + pad_len);
    out.push(0x83); // :method = POST
    out.push(0x87); // :scheme = https
    hpack_literal_indexed_name(&mut out, 1, host.as_bytes());
    hpack_literal_indexed_name(&mut out, 4, norm_path.as_bytes());
    hpack_literal_indexed_name(
        &mut out,
        58,
        b"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
    );
    hpack_literal_indexed_name(&mut out, 51, referer.as_bytes());
    out
}

fn hpack_literal_indexed_name(out: &mut Vec<u8>, index: usize, value: &[u8]) {
    hpack_encode_int(out, 0x00, 4, index);
    hpack_encode_str(out, value);
}

fn hpack_encode_str(out: &mut Vec<u8>, s: &[u8]) {
    hpack_encode_int(out, 0x00, 7, s.len());
    out.extend_from_slice(s);
}

fn hpack_encode_int(out: &mut Vec<u8>, first_byte_mask: u8, prefix_bits: u8, mut val: usize) {
    let max_prefix = (1usize << prefix_bits) - 1;
    if val < max_prefix {
        out.push(first_byte_mask | (val as u8));
    } else {
        out.push(first_byte_mask | (max_prefix as u8));
        val -= max_prefix;
        while val >= 128 {
            out.push(((val & 0x7f) as u8) | 0x80);
            val >>= 7;
        }
        out.push(val as u8);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    fn make_shared() -> Arc<SharedState<Vec<u8>>> {
        Arc::new(SharedState {
            writer: Mutex::new(Vec::<u8>::new()),
            streams: Mutex::new(HashMap::new()),
            shutdown_tcp: Mutex::new(None),
            alive: AtomicBool::new(true),
            next_stream_id: AtomicU32::new(5),
            conn_pending_window: AtomicU32::new(0),
            start_instant: Instant::now(),
            last_rx_ms: AtomicU64::new(0),
            ping_seq: AtomicU64::new(1),
            cfg: XhttpConfig {
                host: "example.com".into(),
                path: "/".into(),
                uuid: [0u8; 16],
            },
        })
    }

    #[test]
    fn slow_stream_does_not_block_h2_reader_thread() {
        let mut wire = Vec::new();
        // Flood stream 1 with more than STREAM_CHANNEL_DEPTH (512) DATA frames without draining stream 1
        for _ in 0..(STREAM_CHANNEL_DEPTH + 32) {
            write_h2_frame(&mut wire, FRAME_DATA, 0, 1, b"AAAA").unwrap();
        }
        // Then deliver a valid VLESS response + payload on stream 3
        write_h2_frame(&mut wire, FRAME_DATA, FLAG_END_STREAM, 3, b"\x00\x00OK").unwrap();

        let (tx1, _rx1) = mpsc::sync_channel::<StreamEvent>(STREAM_CHANNEL_DEPTH);
        let (tx3, rx3) = mpsc::sync_channel::<StreamEvent>(STREAM_CHANNEL_DEPTH);
        let shared = make_shared();
        {
            let mut m = shared.streams.lock().unwrap();
            m.insert(1, tx1);
            m.insert(3, tx3);
        }

        run_reader_loop(Cursor::new(wire), Arc::clone(&shared));

        let ev = rx3.try_recv().expect("stream 3 should receive data");
        match ev {
            StreamEvent::Data { bytes, eof } => {
                assert_eq!(bytes, b"\x00\x00OK");
                assert!(eof);
            }
            _ => panic!("unexpected stream 3 event"),
        }
        let written = shared.writer.lock().unwrap();
        assert!(written.windows(4).any(|w| w[0] == FRAME_RST_STREAM));
    }

    #[test]
    fn window_updates_are_coalesced() {
        let shared = make_shared();
        // Small increments below threshold emit zero WINDOW_UPDATE frames.
        for _ in 0..100 {
            shared.credit_conn_window(16_384);
        }
        assert!(
            shared.writer.lock().unwrap().is_empty(),
            "should not send WINDOW_UPDATE before threshold"
        );
        // Crossing CONN_WINDOW_UPDATE_THRESHOLD (4 MiB) emits exactly ONE WINDOW_UPDATE frame.
        shared.credit_conn_window(CONN_WINDOW_UPDATE_THRESHOLD);
        let written = shared.writer.lock().unwrap();
        assert_eq!(written.len(), 9 + 4, "expected single 13-byte WINDOW_UPDATE frame");
        assert_eq!(written[3], FRAME_WINDOW_UPDATE);
    }

    #[test]
    fn heartbeat_closes_dead_tunnel_on_ping_timeout() {
        let shared = make_shared();
        let s_clone = Arc::clone(&shared);
        run_heartbeat_loop(
            s_clone,
            Duration::from_millis(60),
            Duration::from_millis(120),
        );
        assert!(!shared.alive.load(Ordering::Acquire), "tunnel should self-close after PING timeout");
        let written = shared.writer.lock().unwrap();
        assert!(written.len() >= 9 + 8);
        assert_eq!(written[3], FRAME_PING);
    }

    #[test]
    fn write_h2_frame_combines_header_and_payload() {
        struct CountingWriter {
            calls: usize,
            total: usize,
        }
        impl Write for CountingWriter {
            fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
                self.calls += 1;
                self.total += buf.len();
                Ok(buf.len())
            }
            fn flush(&mut self) -> io::Result<()> {
                Ok(())
            }
        }
        let mut cw = CountingWriter { calls: 0, total: 0 };
        write_h2_frame(&mut cw, FRAME_DATA, 0, 1, b"hello world").unwrap();
        assert_eq!(cw.calls, 1, "header + payload must be emitted in a single write");
        assert_eq!(cw.total, 9 + 11);
    }
}
