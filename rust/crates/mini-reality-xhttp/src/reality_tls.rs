use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes128Gcm, Aes256Gcm, Nonce};
use chacha20poly1305::ChaCha20Poly1305;
use hkdf::Hkdf;
use hmac::{Hmac, Mac};
use sha2::{Digest, Sha256, Sha384, Sha512};
use std::io::{self, Read, Write};
use x25519_dalek::{PublicKey, StaticSecret};

type HmacSha256 = Hmac<Sha256>;
type HmacSha384 = Hmac<Sha384>;
type HmacSha512 = Hmac<Sha512>;

const TLS_CONTENT_CHANGE_CIPHER_SPEC: u8 = 20;
const TLS_CONTENT_ALERT: u8 = 21;
const TLS_CONTENT_HANDSHAKE: u8 = 22;
const TLS_CONTENT_APP_DATA: u8 = 23;

const HS_CLIENT_HELLO: u8 = 1;
const HS_SERVER_HELLO: u8 = 2;
const HS_NEW_SESSION_TICKET: u8 = 4;
const HS_ENCRYPTED_EXTENSIONS: u8 = 8;
const HS_CERTIFICATE: u8 = 11;
const HS_CERTIFICATE_VERIFY: u8 = 15;
const HS_FINISHED: u8 = 20;
const HS_KEY_UPDATE: u8 = 24;

const CS_AES_128_GCM_SHA256: u16 = 0x1301;
const CS_AES_256_GCM_SHA384: u16 = 0x1302;
const CS_CHACHA20_POLY1305_SHA256: u16 = 0x1303;

const HRR_RANDOM: [u8; 32] = [
    0xCF, 0x21, 0xAD, 0x74, 0xE5, 0x9A, 0x61, 0x11, 0xBE, 0x1D, 0x8C, 0x02, 0x1E, 0x65, 0xB8,
    0x91, 0xC2, 0xA2, 0x11, 0x16, 0x7A, 0xBB, 0x8C, 0x5E, 0x07, 0x9E, 0x09, 0xE2, 0xC8, 0xA8,
    0x33, 0x9C,
];

/// Max plaintext bytes per outgoing TLS 1.3 record (RFC 8446 max).
const MAX_OUTGOING_RECORD: usize = 16_384;

#[derive(Debug, Clone)]
pub struct RealityConfig {
    pub server_name: String,
    pub public_key: [u8; 32],
    pub short_id: Vec<u8>, // 0..=8 bytes
    pub alpn: String,      // typically "h2"
}

#[derive(Debug, Clone)]
pub struct HandshakeInfo {
    pub cipher_suite: u16,
    pub negotiated_alpn: Option<String>,
    pub reality_verified: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Suite {
    Aes128GcmSha256,
    Aes256GcmSha384,
    ChaCha20Poly1305Sha256,
}

impl Suite {
    fn from_u16(v: u16) -> Option<Self> {
        match v {
            CS_AES_128_GCM_SHA256 => Some(Self::Aes128GcmSha256),
            CS_AES_256_GCM_SHA384 => Some(Self::Aes256GcmSha384),
            CS_CHACHA20_POLY1305_SHA256 => Some(Self::ChaCha20Poly1305Sha256),
            _ => None,
        }
    }

    fn id(self) -> u16 {
        match self {
            Self::Aes128GcmSha256 => CS_AES_128_GCM_SHA256,
            Self::Aes256GcmSha384 => CS_AES_256_GCM_SHA384,
            Self::ChaCha20Poly1305Sha256 => CS_CHACHA20_POLY1305_SHA256,
        }
    }

    fn key_len(self) -> usize {
        match self {
            Self::Aes128GcmSha256 => 16,
            Self::Aes256GcmSha384 | Self::ChaCha20Poly1305Sha256 => 32,
        }
    }

    fn hash_len(self) -> usize {
        match self {
            Self::Aes128GcmSha256 | Self::ChaCha20Poly1305Sha256 => 32,
            Self::Aes256GcmSha384 => 48,
        }
    }

    fn is_sha384(self) -> bool {
        matches!(self, Self::Aes256GcmSha384)
    }
}

enum Transcript {
    Sha256(Sha256),
    Sha384(Sha384),
}

impl Transcript {
    fn new(suite: Suite) -> Self {
        if suite.is_sha384() {
            Self::Sha384(Sha384::new())
        } else {
            Self::Sha256(Sha256::new())
        }
    }

    fn update(&mut self, data: &[u8]) {
        match self {
            Self::Sha256(h) => h.update(data),
            Self::Sha384(h) => h.update(data),
        }
    }

    fn current_hash(&self) -> Vec<u8> {
        match self {
            Self::Sha256(h) => h.clone().finalize().to_vec(),
            Self::Sha384(h) => h.clone().finalize().to_vec(),
        }
    }

    fn empty_hash(suite: Suite) -> Vec<u8> {
        if suite.is_sha384() {
            Sha384::digest(b"").to_vec()
        } else {
            Sha256::digest(b"").to_vec()
        }
    }
}

enum AeadKey {
    Aes128(Box<Aes128Gcm>),
    Aes256(Box<Aes256Gcm>),
    ChaCha(Box<ChaCha20Poly1305>),
}

impl AeadKey {
    fn new(suite: Suite, key: &[u8]) -> io::Result<Self> {
        match suite {
            Suite::Aes128GcmSha256 => Ok(Self::Aes128(Box::new(
                Aes128Gcm::new_from_slice(key)
                    .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "bad aes128 key"))?,
            ))),
            Suite::Aes256GcmSha384 => Ok(Self::Aes256(Box::new(
                Aes256Gcm::new_from_slice(key)
                    .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "bad aes256 key"))?,
            ))),
            Suite::ChaCha20Poly1305Sha256 => Ok(Self::ChaCha(Box::new(
                ChaCha20Poly1305::new_from_slice(key)
                    .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "bad chacha key"))?,
            ))),
        }
    }

    fn seal(&self, nonce_bytes: &[u8; 12], plaintext: &[u8], aad: &[u8]) -> io::Result<Vec<u8>> {
        let payload = Payload { msg: plaintext, aad };
        let res = match self {
            Self::Aes128(c) => c.encrypt(Nonce::from_slice(nonce_bytes), payload),
            Self::Aes256(c) => c.encrypt(Nonce::from_slice(nonce_bytes), payload),
            Self::ChaCha(c) => c.encrypt(chacha20poly1305::Nonce::from_slice(nonce_bytes), payload),
        };
        res.map_err(|_| io::Error::new(io::ErrorKind::Other, "TLS AEAD encrypt failed"))
    }

    fn open(&self, nonce_bytes: &[u8; 12], ciphertext: &[u8], aad: &[u8]) -> io::Result<Vec<u8>> {
        let payload = Payload { msg: ciphertext, aad };
        let res = match self {
            Self::Aes128(c) => c.decrypt(Nonce::from_slice(nonce_bytes), payload),
            Self::Aes256(c) => c.decrypt(Nonce::from_slice(nonce_bytes), payload),
            Self::ChaCha(c) => c.decrypt(chacha20poly1305::Nonce::from_slice(nonce_bytes), payload),
        };
        res.map_err(|_| io::Error::new(io::ErrorKind::InvalidData, "TLS AEAD decrypt failed"))
    }
}

struct TrafficCipher {
    suite: Suite,
    secret: Vec<u8>,
    key: AeadKey,
    iv: [u8; 12],
    seq: u64,
}

impl TrafficCipher {
    fn from_secret(suite: Suite, secret: Vec<u8>) -> io::Result<Self> {
        let key_bytes = hkdf_expand_label(suite, &secret, b"key", &[], suite.key_len())?;
        let iv_bytes = hkdf_expand_label(suite, &secret, b"iv", &[], 12)?;
        let mut iv = [0u8; 12];
        iv.copy_from_slice(&iv_bytes);
        let key = AeadKey::new(suite, &key_bytes)?;
        Ok(Self {
            suite,
            secret,
            key,
            iv,
            seq: 0,
        })
    }

    fn update_key(&mut self) -> io::Result<()> {
        let next = hkdf_expand_label(
            self.suite,
            &self.secret,
            b"traffic upd",
            &[],
            self.suite.hash_len(),
        )?;
        *self = Self::from_secret(self.suite, next)?;
        Ok(())
    }

    fn next_nonce(&mut self) -> [u8; 12] {
        let mut nonce = self.iv;
        let seq_bytes = self.seq.to_be_bytes();
        for i in 0..8 {
            nonce[4 + i] ^= seq_bytes[i];
        }
        self.seq = self.seq.wrapping_add(1);
        nonce
    }

    fn encrypt_record(&mut self, inner_type: u8, payload: &[u8]) -> io::Result<Vec<u8>> {
        let mut inner = Vec::with_capacity(payload.len() + 1);
        inner.extend_from_slice(payload);
        inner.push(inner_type);

        let ct_len = inner.len() + 16;
        let header = [
            TLS_CONTENT_APP_DATA,
            0x03,
            0x03,
            (ct_len >> 8) as u8,
            (ct_len & 0xff) as u8,
        ];
        let nonce = self.next_nonce();
        let ct = self.key.seal(&nonce, &inner, &header)?;

        let mut rec = Vec::with_capacity(5 + ct.len());
        rec.extend_from_slice(&header);
        rec.extend_from_slice(&ct);
        Ok(rec)
    }

    fn decrypt_record(&mut self, header: &[u8; 5], ciphertext: &[u8]) -> io::Result<(u8, Vec<u8>)> {
        let nonce = self.next_nonce();
        let mut pt = self.key.open(&nonce, ciphertext, header)?;
        while pt.last() == Some(&0) {
            pt.pop();
        }
        let inner_type = pt.pop().ok_or_else(|| {
            io::Error::new(io::ErrorKind::InvalidData, "empty TLSInnerPlaintext")
        })?;
        Ok((inner_type, pt))
    }
}

pub struct RealityReader<R: Read> {
    io: R,
    cipher: TrafficCipher,
    pending: Vec<u8>,
    pending_pos: usize,
}

pub struct RealityWriter<W: Write> {
    io: W,
    cipher: TrafficCipher,
}

impl<R: Read> RealityReader<R> {
    fn fill_pending(&mut self) -> io::Result<usize> {
        self.pending.clear();
        self.pending_pos = 0;

        loop {
            let (rec_type, header, body) = read_raw_record(&mut self.io)?;
            match rec_type {
                TLS_CONTENT_CHANGE_CIPHER_SPEC => continue,
                TLS_CONTENT_ALERT => {
                    if body.len() >= 2 && body[1] == 0 {
                        return Ok(0); // close_notify
                    }
                    return Err(io::Error::new(
                        io::ErrorKind::ConnectionReset,
                        format!("plaintext TLS alert: {:02x?}", body),
                    ));
                }
                TLS_CONTENT_APP_DATA => {
                    let (inner_type, pt) = self.cipher.decrypt_record(&header, &body)?;
                    match inner_type {
                        TLS_CONTENT_APP_DATA => {
                            if pt.is_empty() {
                                continue;
                            }
                            self.pending = pt;
                            return Ok(self.pending.len());
                        }
                        TLS_CONTENT_HANDSHAKE => {
                            // Post-handshake messages: ignore NewSessionTicket; apply KeyUpdate if sent.
                            let mut off = 0;
                            while off + 4 <= pt.len() {
                                let mtype = pt[off];
                                let mlen = ((pt[off + 1] as usize) << 16)
                                    | ((pt[off + 2] as usize) << 8)
                                    | (pt[off + 3] as usize);
                                if off + 4 + mlen > pt.len() {
                                    break;
                                }
                                if mtype == HS_KEY_UPDATE {
                                    self.cipher.update_key()?;
                                } else if mtype == HS_NEW_SESSION_TICKET {
                                    // ignore session tickets
                                }
                                off += 4 + mlen;
                            }
                            continue;
                        }
                        TLS_CONTENT_ALERT => {
                            if pt.len() >= 2 && pt[1] == 0 {
                                return Ok(0); // close_notify
                            }
                            return Err(io::Error::new(
                                io::ErrorKind::ConnectionReset,
                                format!("encrypted TLS alert: {:02x?}", pt),
                            ));
                        }
                        _ => continue,
                    }
                }
                _ => {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidData,
                        format!("unexpected TLS record type: {rec_type}"),
                    ));
                }
            }
        }
    }
}

impl<R: Read> Read for RealityReader<R> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        if self.pending_pos >= self.pending.len() {
            let n = self.fill_pending()?;
            if n == 0 {
                return Ok(0);
            }
        }
        let avail = &self.pending[self.pending_pos..];
        let take = avail.len().min(buf.len());
        buf[..take].copy_from_slice(&avail[..take]);
        self.pending_pos += take;
        Ok(take)
    }
}

impl<W: Write> Write for RealityWriter<W> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        if buf.is_empty() {
            return Ok(0);
        }
        let chunk_len = buf.len().min(MAX_OUTGOING_RECORD);
        let rec = self.cipher.encrypt_record(TLS_CONTENT_APP_DATA, &buf[..chunk_len])?;
        self.io.write_all(&rec)?;
        Ok(chunk_len)
    }

    fn flush(&mut self) -> io::Result<()> {
        self.io.flush()
    }
}

/// Performs a full TLS 1.3 + XTLS-REALITY handshake and returns independent reader/writer halves.
pub fn connect_reality_split<R: Read, W: Write>(
    mut reader: R,
    mut writer: W,
    cfg: &RealityConfig,
    unix_secs: u32,
) -> io::Result<(RealityReader<R>, RealityWriter<W>, HandshakeInfo)> {
    if cfg.short_id.len() > 8 {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "REALITY short_id must be <= 8 bytes",
        ));
    }

    // 1. Generate ephemeral X25519 keypair + 32-byte ClientHello.random
    let mut eph_priv_bytes = [0u8; 32];
    let mut client_random = [0u8; 32];
    getrandom::getrandom(&mut eph_priv_bytes)
        .map_err(|e| io::Error::new(io::ErrorKind::Other, format!("rng error: {e}")))?;
    getrandom::getrandom(&mut client_random)
        .map_err(|e| io::Error::new(io::ErrorKind::Other, format!("rng error: {e}")))?;

    let eph_secret = StaticSecret::from(eph_priv_bytes);
    let eph_pub = PublicKey::from(&eph_secret);

    // 2. Build ClientHello handshake bytes with zeroed 32-byte SessionID at offset 39..71
    let mut raw_ch = build_client_hello(&client_random, eph_pub.as_bytes(), &cfg.server_name, &cfg.alpn);

    // 3. Derive REALITY auth_key = HKDF-SHA256(ikm = X25519(eph_priv, server_pub), salt = random[0..20], info = "REALITY", len = 32)
    let server_reality_pub = PublicKey::from(cfg.public_key);
    let reality_shared = eph_secret.diffie_hellman(&server_reality_pub);
    let hk = Hkdf::<Sha256>::new(Some(&client_random[..20]), reality_shared.as_bytes());
    let mut auth_key = [0u8; 32];
    hk.expand(b"REALITY", &mut auth_key)
        .map_err(|_| io::Error::new(io::ErrorKind::Other, "REALITY HKDF failed"))?;

    // 4. Encrypt 16-byte REALITY plaintext into 32-byte SessionID using AES-256-GCM(auth_key)
    // Plaintext layout: [ver_major, ver_minor, ver_patch, 0, timestamp_u32_be(4), short_id(8)]
    let mut pt = [0u8; 16];
    pt[0] = 25;
    pt[1] = 3;
    pt[2] = 6;
    pt[3] = 0;
    pt[4..8].copy_from_slice(&unix_secs.to_be_bytes());
    pt[8..8 + cfg.short_id.len()].copy_from_slice(&cfg.short_id);

    let reality_aead = Aes256Gcm::new_from_slice(&auth_key)
        .map_err(|_| io::Error::new(io::ErrorKind::Other, "REALITY AES256 init failed"))?;
    let sealed_sid = reality_aead
        .encrypt(
            Nonce::from_slice(&client_random[20..32]),
            Payload {
                msg: &pt,
                aad: &raw_ch,
            },
        )
        .map_err(|_| io::Error::new(io::ErrorKind::Other, "REALITY SessionID seal failed"))?;
    if sealed_sid.len() != 32 {
        return Err(io::Error::new(io::ErrorKind::Other, "unexpected sealed SessionID length"));
    }
    raw_ch[39..71].copy_from_slice(&sealed_sid);

    // 5. Send ClientHello record
    write_raw_record(&mut writer, TLS_CONTENT_HANDSHAKE, &raw_ch)?;
    writer.flush()?;

    // 6. Read ServerHello (ignoring CCS)
    let raw_sh = loop {
        let (rec_type, _hdr, body) = read_raw_record(&mut reader)?;
        match rec_type {
            TLS_CONTENT_CHANGE_CIPHER_SPEC => continue,
            TLS_CONTENT_ALERT => {
                return Err(io::Error::new(
                    io::ErrorKind::ConnectionRefused,
                    format!("server sent TLS alert during ServerHello: {:02x?}", body),
                ));
            }
            TLS_CONTENT_HANDSHAKE => {
                if body.len() < 4 || body[0] != HS_SERVER_HELLO {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidData,
                        format!("expected ServerHello, got handshake type {:?}", body.first()),
                    ));
                }
                let mlen = ((body[1] as usize) << 16)
                    | ((body[2] as usize) << 8)
                    | (body[3] as usize);
                if 4 + mlen > body.len() {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidData,
                        "truncated ServerHello",
                    ));
                }
                break body[..4 + mlen].to_vec();
            }
            other => {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidData,
                    format!("unexpected TLS record before ServerHello: {other}"),
                ));
            }
        }
    };

    let (suite, server_key_share) = parse_server_hello(&raw_sh)?;

    // 7. Compute TLS 1.3 handshake secrets
    let mut transcript = Transcript::new(suite);
    transcript.update(&raw_ch);
    transcript.update(&raw_sh);
    let ch_sh_hash = transcript.current_hash();

    let tls_shared = eph_secret.diffie_hellman(&PublicKey::from(server_key_share));
    let zeros = vec![0u8; suite.hash_len()];
    let early_secret = hkdf_extract(suite, &zeros, &zeros);
    let derived_early = derive_secret(suite, &early_secret, b"derived", &Transcript::empty_hash(suite))?;
    let handshake_secret = hkdf_extract(suite, &derived_early, tls_shared.as_bytes());

    let c_hs_traffic = derive_secret(suite, &handshake_secret, b"c hs traffic", &ch_sh_hash)?;
    let s_hs_traffic = derive_secret(suite, &handshake_secret, b"s hs traffic", &ch_sh_hash)?;

    let mut s_hs_cipher = TrafficCipher::from_secret(suite, s_hs_traffic.clone())?;
    let mut c_hs_cipher = TrafficCipher::from_secret(suite, c_hs_traffic.clone())?;

    // 8. Receive encrypted handshake messages: EncryptedExtensions, Certificate, CertificateVerify, Finished
    let mut hs_buf: Vec<u8> = Vec::new();
    let mut negotiated_alpn: Option<String> = None;
    let mut reality_verified = false;
    let mut server_finished_ok = false;

    while !server_finished_ok {
        let (rec_type, hdr, body) = read_raw_record(&mut reader)?;
        match rec_type {
            TLS_CONTENT_CHANGE_CIPHER_SPEC => continue,
            TLS_CONTENT_ALERT => {
                return Err(io::Error::new(
                    io::ErrorKind::ConnectionAborted,
                    format!("TLS alert during handshake: {:02x?}", body),
                ));
            }
            TLS_CONTENT_APP_DATA => {
                let (inner_type, pt) = s_hs_cipher.decrypt_record(&hdr, &body)?;
                if inner_type == TLS_CONTENT_ALERT {
                    return Err(io::Error::new(
                        io::ErrorKind::ConnectionAborted,
                        format!("encrypted TLS alert during handshake: {:02x?}", pt),
                    ));
                }
                if inner_type != TLS_CONTENT_HANDSHAKE {
                    continue;
                }
                hs_buf.extend_from_slice(&pt);

                // Process all complete handshake messages buffered so far
                let mut consumed = 0usize;
                while consumed + 4 <= hs_buf.len() {
                    let mtype = hs_buf[consumed];
                    let mlen = ((hs_buf[consumed + 1] as usize) << 16)
                        | ((hs_buf[consumed + 2] as usize) << 8)
                        | (hs_buf[consumed + 3] as usize);
                    if consumed + 4 + mlen > hs_buf.len() {
                        break;
                    }
                    let msg = &hs_buf[consumed..consumed + 4 + mlen];
                    let payload = &msg[4..];

                    match mtype {
                        HS_ENCRYPTED_EXTENSIONS => {
                            negotiated_alpn = parse_encrypted_extensions_alpn(payload);
                            transcript.update(msg);
                        }
                        HS_CERTIFICATE => {
                            if let Some(leaf_der) = extract_first_cert_der(payload) {
                                reality_verified = verify_reality_cert(leaf_der, &auth_key);
                            }
                            transcript.update(msg);
                        }
                        HS_CERTIFICATE_VERIFY => {
                            transcript.update(msg);
                        }
                        HS_FINISHED => {
                            let expected_hash = transcript.current_hash();
                            let finished_key = hkdf_expand_label(
                                suite,
                                &s_hs_traffic,
                                b"finished",
                                &[],
                                suite.hash_len(),
                            )?;
                            let expected_verify = hmac_hash(suite, &finished_key, &expected_hash);
                            if payload != expected_verify.as_slice() {
                                return Err(io::Error::new(
                                    io::ErrorKind::InvalidData,
                                    "server TLS 1.3 Finished verify_data mismatch",
                                ));
                            }
                            transcript.update(msg);
                            server_finished_ok = true;
                        }
                        _ => {
                            transcript.update(msg);
                        }
                    }
                    consumed += 4 + mlen;
                }
                if consumed > 0 {
                    hs_buf.drain(..consumed);
                }
            }
            other => {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidData,
                    format!("unexpected record type {other} during encrypted handshake"),
                ));
            }
        }
    }

    if !reality_verified {
        return Err(io::Error::new(
            io::ErrorKind::PermissionDenied,
            "REALITY authentication FAILED: server returned decoy/real cert instead of REALITY temporary cert (check public_key, short_id, server_name, or system clock)",
        ));
    }

    // 9. Derive Application Traffic Secrets from transcript up to Server Finished
    let server_fin_hash = transcript.current_hash();
    let derived_hs = derive_secret(
        suite,
        &handshake_secret,
        b"derived",
        &Transcript::empty_hash(suite),
    )?;
    let master_secret = hkdf_extract(suite, &derived_hs, &zeros);
    let c_ap_traffic = derive_secret(suite, &master_secret, b"c ap traffic", &server_fin_hash)?;
    let s_ap_traffic = derive_secret(suite, &master_secret, b"s ap traffic", &server_fin_hash)?;

    // 10. Send Client ChangeCipherSpec (compat) + Encrypted Client Finished
    let c_fin_key = hkdf_expand_label(suite, &c_hs_traffic, b"finished", &[], suite.hash_len())?;
    let c_verify_data = hmac_hash(suite, &c_fin_key, &server_fin_hash);
    let mut c_fin_msg = Vec::with_capacity(4 + c_verify_data.len());
    c_fin_msg.push(HS_FINISHED);
    c_fin_msg.push(0);
    c_fin_msg.push(0);
    c_fin_msg.push(c_verify_data.len() as u8);
    c_fin_msg.extend_from_slice(&c_verify_data);

    write_raw_record(&mut writer, TLS_CONTENT_CHANGE_CIPHER_SPEC, &[1])?;
    let enc_fin = c_hs_cipher.encrypt_record(TLS_CONTENT_HANDSHAKE, &c_fin_msg)?;
    writer.write_all(&enc_fin)?;
    writer.flush()?;

    // 11. Switch to Application Traffic Ciphers
    let reader_cipher = TrafficCipher::from_secret(suite, s_ap_traffic)?;
    let writer_cipher = TrafficCipher::from_secret(suite, c_ap_traffic)?;

    Ok((
        RealityReader {
            io: reader,
            cipher: reader_cipher,
            pending: Vec::new(),
            pending_pos: 0,
        },
        RealityWriter {
            io: writer,
            cipher: writer_cipher,
        },
        HandshakeInfo {
            cipher_suite: suite.id(),
            negotiated_alpn,
            reality_verified,
        },
    ))
}

fn build_client_hello(
    random: &[u8; 32],
    x25519_pub: &[u8; 32],
    server_name: &str,
    alpn: &str,
) -> Vec<u8> {
    let mut body = Vec::with_capacity(320);
    // legacy_version = TLS 1.2 (0x0303)
    body.extend_from_slice(&[0x03, 0x03]);
    // random (32 bytes)
    body.extend_from_slice(random);
    // legacy_session_id (32 zero bytes, at raw_ch offset 39..71)
    body.push(32);
    body.extend_from_slice(&[0u8; 32]);
    // cipher_suites: TLS_AES_128_GCM_SHA256, TLS_AES_256_GCM_SHA384, TLS_CHACHA20_POLY1305_SHA256
    body.extend_from_slice(&[0x00, 0x06, 0x13, 0x01, 0x13, 0x02, 0x13, 0x03]);
    // legacy_compression_methods: [null]
    body.extend_from_slice(&[0x01, 0x00]);

    // Extensions
    let mut exts = Vec::with_capacity(200);

    // 1. server_name (0x0000)
    if !server_name.is_empty() {
        let sn = server_name.as_bytes();
        let list_len = 3 + sn.len();
        push_u16(&mut exts, 0x0000);
        push_u16(&mut exts, (2 + list_len) as u16);
        push_u16(&mut exts, list_len as u16);
        exts.push(0x00); // host_name
        push_u16(&mut exts, sn.len() as u16);
        exts.extend_from_slice(sn);
    }

    // 2. supported_groups (0x000a): x25519 (0x001d)
    push_u16(&mut exts, 0x000a);
    push_u16(&mut exts, 4);
    push_u16(&mut exts, 2);
    push_u16(&mut exts, 0x001d);

    // 3. alpn (0x0010)
    if !alpn.is_empty() {
        let ab = alpn.as_bytes();
        push_u16(&mut exts, 0x0010);
        push_u16(&mut exts, (3 + ab.len()) as u16);
        push_u16(&mut exts, (1 + ab.len()) as u16);
        exts.push(ab.len() as u8);
        exts.extend_from_slice(ab);
    }

    // 4. signature_algorithms (0x000d)
    let sig_algs: &[u16] = &[
        0x0403, // ecdsa_secp256r1_sha256
        0x0804, // rsa_pss_rsae_sha256
        0x0401, // rsa_pkcs1_sha256
        0x0807, // ed25519
        0x0503, // ecdsa_secp384r1_sha384
        0x0805, // rsa_pss_rsae_sha384
        0x0501, // rsa_pkcs1_sha384
        0x0806, // rsa_pss_rsae_sha512
        0x0601, // rsa_pkcs1_sha512
    ];
    push_u16(&mut exts, 0x000d);
    push_u16(&mut exts, (2 + sig_algs.len() * 2) as u16);
    push_u16(&mut exts, (sig_algs.len() * 2) as u16);
    for &alg in sig_algs {
        push_u16(&mut exts, alg);
    }

    // 5. psk_key_exchange_modes (0x002d): psk_dhe_ke (1)
    push_u16(&mut exts, 0x002d);
    push_u16(&mut exts, 2);
    exts.push(1);
    exts.push(1);

    // 6. supported_versions (0x002b): TLS 1.3 (0x0304)
    push_u16(&mut exts, 0x002b);
    push_u16(&mut exts, 3);
    exts.push(2);
    push_u16(&mut exts, 0x0304);

    // 7. key_share (0x0033): x25519 (0x001d) + 32B pub
    push_u16(&mut exts, 0x0033);
    push_u16(&mut exts, 2 + 2 + 2 + 32);
    push_u16(&mut exts, 2 + 2 + 32);
    push_u16(&mut exts, 0x001d);
    push_u16(&mut exts, 32);
    exts.extend_from_slice(x25519_pub);

    push_u16(&mut body, exts.len() as u16);
    body.extend_from_slice(&exts);

    // Wrap in handshake header: [0x01, len(3B)]
    let mut raw = Vec::with_capacity(4 + body.len());
    raw.push(HS_CLIENT_HELLO);
    raw.push(((body.len() >> 16) & 0xff) as u8);
    raw.push(((body.len() >> 8) & 0xff) as u8);
    raw.push((body.len() & 0xff) as u8);
    raw.extend_from_slice(&body);
    raw
}

fn parse_server_hello(raw_sh: &[u8]) -> io::Result<(Suite, [u8; 32])> {
    if raw_sh.len() < 4 + 2 + 32 + 1 {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "ServerHello too short"));
    }
    let body = &raw_sh[4..];
    if &body[2..34] == &HRR_RANDOM {
        return Err(io::Error::new(
            io::ErrorKind::Unsupported,
            "server requested HelloRetryRequest (unsupported in minimal client)",
        ));
    }
    let sid_len = body[34] as usize;
    let mut pos = 35 + sid_len;
    if pos + 3 + 2 > body.len() {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "ServerHello truncated"));
    }
    let cs_u16 = u16::from_be_bytes([body[pos], body[pos + 1]]);
    let suite = Suite::from_u16(cs_u16).ok_or_else(|| {
        io::Error::new(
            io::ErrorKind::Unsupported,
            format!("unsupported cipher suite 0x{cs_u16:04x}"),
        )
    })?;
    pos += 3; // cipher_suite(2) + compression_method(1)

    let ext_len = u16::from_be_bytes([body[pos], body[pos + 1]]) as usize;
    pos += 2;
    let ext_end = pos + ext_len;
    if ext_end > body.len() {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "ServerHello extensions truncated"));
    }

    let mut is_tls13 = false;
    let mut server_pub: Option<[u8; 32]> = None;

    while pos + 4 <= ext_end {
        let etype = u16::from_be_bytes([body[pos], body[pos + 1]]);
        let elen = u16::from_be_bytes([body[pos + 2], body[pos + 3]]) as usize;
        pos += 4;
        if pos + elen > ext_end {
            break;
        }
        let edata = &body[pos..pos + elen];
        match etype {
            0x002b if elen == 2 && edata == [0x03, 0x04] => is_tls13 = true,
            0x0033 if elen >= 4 => {
                let group = u16::from_be_bytes([edata[0], edata[1]]);
                let klen = u16::from_be_bytes([edata[2], edata[3]]) as usize;
                if group == 0x001d && klen == 32 && 4 + 32 <= elen {
                    let mut pk = [0u8; 32];
                    pk.copy_from_slice(&edata[4..36]);
                    server_pub = Some(pk);
                }
            }
            _ => {}
        }
        pos += elen;
    }

    if !is_tls13 {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "server did not select TLS 1.3"));
    }
    let pk = server_pub.ok_or_else(|| {
        io::Error::new(io::ErrorKind::InvalidData, "ServerHello missing X25519 key_share")
    })?;
    Ok((suite, pk))
}

fn parse_encrypted_extensions_alpn(payload: &[u8]) -> Option<String> {
    if payload.len() < 2 {
        return None;
    }
    let ext_len = u16::from_be_bytes([payload[0], payload[1]]) as usize;
    let mut pos = 2;
    let end = (2 + ext_len).min(payload.len());
    while pos + 4 <= end {
        let etype = u16::from_be_bytes([payload[pos], payload[pos + 1]]);
        let elen = u16::from_be_bytes([payload[pos + 2], payload[pos + 3]]) as usize;
        pos += 4;
        if pos + elen > end {
            break;
        }
        if etype == 0x0010 && elen >= 3 {
            let slen = payload[pos + 2] as usize;
            if 3 + slen <= elen {
                return String::from_utf8(payload[pos + 3..pos + 3 + slen].to_vec()).ok();
            }
        }
        pos += elen;
    }
    None
}

fn extract_first_cert_der(payload: &[u8]) -> Option<&[u8]> {
    // TLS 1.3 Certificate: request_context_len(1) + context + cert_list_len(3) + cert_len(3) + cert_der + ext_len(2)
    if payload.is_empty() {
        return None;
    }
    let ctx_len = payload[0] as usize;
    let pos = 1 + ctx_len;
    if pos + 6 > payload.len() {
        return None;
    }
    let cert_len = ((payload[pos + 3] as usize) << 16)
        | ((payload[pos + 4] as usize) << 8)
        | (payload[pos + 5] as usize);
    let cert_start = pos + 6;
    if cert_start + cert_len > payload.len() {
        return None;
    }
    Some(&payload[cert_start..cert_start + cert_len])
}

/// Verifies REALITY temporary Ed25519 certificate:
/// X.509 signatureValue == HMAC-SHA512(auth_key, ed25519_public_key).
fn verify_reality_cert(cert_der: &[u8], auth_key: &[u8; 32]) -> bool {
    // Parse outer Certificate SEQUENCE { tbsCertificate, signatureAlgorithm, signatureValue }
    let Ok((tag, inner, _)) = read_der_tlv(cert_der) else {
        return false;
    };
    if tag != 0x30 {
        return false;
    }
    let Ok((_, tbs, rest)) = read_der_tlv(inner) else {
        return false;
    };
    let Ok((_, _sig_alg, rest)) = read_der_tlv(rest) else {
        return false;
    };
    let Ok((sig_tag, sig_bits, _)) = read_der_tlv(rest) else {
        return false;
    };
    if sig_tag != 0x03 || sig_bits.len() != 65 || sig_bits[0] != 0x00 {
        return false;
    }
    let cert_sig = &sig_bits[1..65];

    // Find Ed25519 SPKI pattern inside tbsCertificate:
    // SEQUENCE { OID 1.3.101.112 (06 03 2B 65 70) }, BIT STRING (03 21 00 <32B pub>)
    const ED25519_SPKI_MARKER: &[u8] = &[0x06, 0x03, 0x2B, 0x65, 0x70, 0x03, 0x21, 0x00];
    let Some(idx) = tbs
        .windows(ED25519_SPKI_MARKER.len())
        .position(|w| w == ED25519_SPKI_MARKER)
    else {
        return false;
    };
    let pub_start = idx + ED25519_SPKI_MARKER.len();
    if pub_start + 32 > tbs.len() {
        return false;
    }
    let ed25519_pub = &tbs[pub_start..pub_start + 32];

    let Ok(mut mac) = <HmacSha512 as Mac>::new_from_slice(auth_key) else {
        return false;
    };
    mac.update(ed25519_pub);
    let expected = mac.finalize().into_bytes();
    expected.as_slice() == cert_sig
}

fn read_der_tlv(input: &[u8]) -> Result<(u8, &[u8], &[u8]), ()> {
    if input.len() < 2 {
        return Err(());
    }
    let tag = input[0];
    let first_len = input[1];
    let (len, header_len) = if (first_len & 0x80) == 0 {
        (first_len as usize, 2)
    } else {
        let count = (first_len & 0x7f) as usize;
        if count == 0 || count > 4 || 2 + count > input.len() {
            return Err(());
        }
        let mut l = 0usize;
        for i in 0..count {
            l = (l << 8) | (input[2 + i] as usize);
        }
        (l, 2 + count)
    };
    if header_len + len > input.len() {
        return Err(());
    }
    Ok((
        tag,
        &input[header_len..header_len + len],
        &input[header_len + len..],
    ))
}

fn hkdf_extract(suite: Suite, salt: &[u8], ikm: &[u8]) -> Vec<u8> {
    if suite.is_sha384() {
        let (prk, _) = Hkdf::<Sha384>::extract(Some(salt), ikm);
        prk.to_vec()
    } else {
        let (prk, _) = Hkdf::<Sha256>::extract(Some(salt), ikm);
        prk.to_vec()
    }
}

fn hkdf_expand_label(
    suite: Suite,
    secret: &[u8],
    label: &[u8],
    context: &[u8],
    out_len: usize,
) -> io::Result<Vec<u8>> {
    let mut hkdf_label = Vec::with_capacity(2 + 1 + 6 + label.len() + 1 + context.len());
    push_u16(&mut hkdf_label, out_len as u16);
    hkdf_label.push((6 + label.len()) as u8);
    hkdf_label.extend_from_slice(b"tls13 ");
    hkdf_label.extend_from_slice(label);
    hkdf_label.push(context.len() as u8);
    hkdf_label.extend_from_slice(context);

    let mut out = vec![0u8; out_len];
    if suite.is_sha384() {
        let hk = Hkdf::<Sha384>::from_prk(secret)
            .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "bad SHA384 PRK"))?;
        hk.expand(&hkdf_label, &mut out)
            .map_err(|_| io::Error::new(io::ErrorKind::Other, "HKDF-SHA384 expand failed"))?;
    } else {
        let hk = Hkdf::<Sha256>::from_prk(secret)
            .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "bad SHA256 PRK"))?;
        hk.expand(&hkdf_label, &mut out)
            .map_err(|_| io::Error::new(io::ErrorKind::Other, "HKDF-SHA256 expand failed"))?;
    }
    Ok(out)
}

fn derive_secret(
    suite: Suite,
    secret: &[u8],
    label: &[u8],
    transcript_hash: &[u8],
) -> io::Result<Vec<u8>> {
    hkdf_expand_label(suite, secret, label, transcript_hash, suite.hash_len())
}

fn hmac_hash(suite: Suite, key: &[u8], data: &[u8]) -> Vec<u8> {
    if suite.is_sha384() {
        let mut mac = <HmacSha384 as Mac>::new_from_slice(key).expect("hmac key");
        mac.update(data);
        mac.finalize().into_bytes().to_vec()
    } else {
        let mut mac = <HmacSha256 as Mac>::new_from_slice(key).expect("hmac key");
        mac.update(data);
        mac.finalize().into_bytes().to_vec()
    }
}

fn write_raw_record<W: Write>(w: &mut W, rec_type: u8, body: &[u8]) -> io::Result<()> {
    let header = [
        rec_type,
        0x03,
        0x03,
        (body.len() >> 8) as u8,
        (body.len() & 0xff) as u8,
    ];
    w.write_all(&header)?;
    w.write_all(body)?;
    Ok(())
}

fn read_raw_record<R: Read>(r: &mut R) -> io::Result<(u8, [u8; 5], Vec<u8>)> {
    let mut header = [0u8; 5];
    r.read_exact(&mut header)?;
    let len = u16::from_be_bytes([header[3], header[4]]) as usize;
    if len > 18432 {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("TLS record too large: {len}"),
        ));
    }
    let mut body = vec![0u8; len];
    r.read_exact(&mut body)?;
    Ok((header[0], header, body))
}

fn push_u16(buf: &mut Vec<u8>, v: u16) {
    buf.extend_from_slice(&v.to_be_bytes());
}

