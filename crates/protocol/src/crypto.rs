//! Session crypto: key derivation, AES-256-GCM frames and datagrams, replay
//! protection and pairing codes. Pure functions; callers supply randomness.
//!
//! Handshake (see docs/protocol.md):
//! 1. client → Hello {mode, device id, client nonce}            (plaintext)
//! 2. server → Challenge {server id, server nonce}               (plaintext)
//! 3. both derive keys = HKDF-SHA256(ikm, salt = nonces + server id)
//!    where ikm = the device's 32-byte secret (connect) or the pairing code (pair)
//! 4. everything after is AEAD-encrypted; a frame that fails to decrypt ends
//!    the connection. The client's first frame is Ready, which proves it has
//!    the key; the server's encrypted reply proves the server has it too.

use aes_gcm::aead::{Aead, Payload};
use aes_gcm::{Aes256Gcm, KeyInit};
use hkdf::Hkdf;
use sha2::Sha256;

pub const ID_LEN: usize = 16;
pub const NONCE_LEN: usize = 16;
pub const SECRET_LEN: usize = 32;
pub const TAG_LEN: usize = 16;

pub type Id = [u8; ID_LEN];
pub type HandshakeNonce = [u8; NONCE_LEN];
pub type Secret = [u8; SECRET_LEN];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct CryptoError;

impl std::fmt::Display for CryptoError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "decryption failed (wrong key or tampered data)")
    }
}

impl std::error::Error for CryptoError {}

/// The three keys of a session, one per direction and transport.
#[derive(Clone, PartialEq, Eq)]
pub struct SessionKeys {
    pub c2s_tcp: [u8; 32],
    pub s2c_tcp: [u8; 32],
    pub c2s_udp: [u8; 32],
}

impl std::fmt::Debug for SessionKeys {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("SessionKeys(..)") // never print keys
    }
}

/// HKDF "info" strings: pairing and normal connections never share keys
/// even if the inputs happened to match.
const INFO_CONNECT: &[u8] = b"remotepad v4 connect";
const INFO_PAIR: &[u8] = b"remotepad v4 pair";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum KeyPurpose {
    /// ikm = the device's long-term secret.
    Connect,
    /// ikm = the normalized pairing code (ASCII).
    Pair,
}

pub fn derive_session_keys(
    purpose: KeyPurpose,
    ikm: &[u8],
    client_nonce: &HandshakeNonce,
    server_nonce: &HandshakeNonce,
    server_id: &Id,
) -> SessionKeys {
    let mut salt = [0u8; NONCE_LEN * 2 + ID_LEN];
    salt[..16].copy_from_slice(client_nonce);
    salt[16..32].copy_from_slice(server_nonce);
    salt[32..].copy_from_slice(server_id);
    let info = match purpose {
        KeyPurpose::Connect => INFO_CONNECT,
        KeyPurpose::Pair => INFO_PAIR,
    };
    let mut okm = [0u8; 96];
    Hkdf::<Sha256>::new(Some(&salt), ikm)
        .expand(info, &mut okm)
        .expect("96 bytes is a valid HKDF-SHA256 output length");
    let mut keys = SessionKeys {
        c2s_tcp: [0; 32],
        s2c_tcp: [0; 32],
        c2s_udp: [0; 32],
    };
    keys.c2s_tcp.copy_from_slice(&okm[..32]);
    keys.s2c_tcp.copy_from_slice(&okm[32..64]);
    keys.c2s_udp.copy_from_slice(&okm[64..]);
    keys
}

/// Mixed into every nonce so different directions and transports can never
/// produce the same nonce, even if keys were ever shared.
const DIR_C2S_TCP: [u8; 4] = *b"CTcp";
const DIR_S2C_TCP: [u8; 4] = *b"STcp";
const DIR_C2S_UDP: [u8; 4] = *b"CUdp";

fn nonce(dir: [u8; 4], counter: u64) -> aes_gcm::Nonce<aes_gcm::aead::consts::U12> {
    let mut n = [0u8; 12];
    n[..4].copy_from_slice(&dir);
    n[4..].copy_from_slice(&counter.to_be_bytes());
    n.into()
}

/// Encrypts or decrypts the TCP frames of one direction. TCP delivers in
/// order, so both sides simply count frames: frame N uses nonce N.
pub struct FrameCipher {
    cipher: Aes256Gcm,
    dir: [u8; 4],
    counter: u64,
}

impl FrameCipher {
    pub fn client_to_server(keys: &SessionKeys) -> Self {
        Self::new(&keys.c2s_tcp, DIR_C2S_TCP)
    }

    pub fn server_to_client(keys: &SessionKeys) -> Self {
        Self::new(&keys.s2c_tcp, DIR_S2C_TCP)
    }

    fn new(key: &[u8; 32], dir: [u8; 4]) -> Self {
        FrameCipher {
            cipher: Aes256Gcm::new_from_slice(key).expect("32-byte key"),
            dir,
            counter: 0,
        }
    }

    pub fn seal(&mut self, plaintext: &[u8]) -> Vec<u8> {
        let out = self
            .cipher
            .encrypt(&nonce(self.dir, self.counter), plaintext)
            .expect("AES-GCM encryption of an in-memory buffer can't fail");
        self.counter += 1;
        out
    }

    pub fn open(&mut self, ciphertext: &[u8]) -> Result<Vec<u8>, CryptoError> {
        let out = self
            .cipher
            .decrypt(&nonce(self.dir, self.counter), ciphertext)
            .map_err(|_| CryptoError)?;
        self.counter += 1;
        Ok(out)
    }
}

/// Encrypts or decrypts client-to-server datagrams. Each carries its counter
/// in the (authenticated, unencrypted) header.
pub struct DatagramCipher {
    cipher: Aes256Gcm,
}

impl DatagramCipher {
    pub fn new(keys: &SessionKeys) -> Self {
        DatagramCipher {
            cipher: Aes256Gcm::new_from_slice(&keys.c2s_udp).expect("32-byte key"),
        }
    }

    /// `header` is authenticated but sent in the clear.
    pub fn seal(&self, counter: u64, header: &[u8], plaintext: &[u8]) -> Vec<u8> {
        self.cipher
            .encrypt(&nonce(DIR_C2S_UDP, counter), Payload { msg: plaintext, aad: header })
            .expect("AES-GCM encryption of an in-memory buffer can't fail")
    }

    pub fn open(&self, counter: u64, header: &[u8], ciphertext: &[u8]) -> Result<Vec<u8>, CryptoError> {
        self.cipher
            .decrypt(&nonce(DIR_C2S_UDP, counter), Payload { msg: ciphertext, aad: header })
            .map_err(|_| CryptoError)
    }
}

/// Accepts each datagram counter at most once, and nothing more than 64
/// behind the newest. Only feed it counters of datagrams that decrypted,
/// or forged packets could push the window forward.
#[derive(Debug, Default, Clone)]
pub struct ReplayWindow {
    highest: Option<u64>,
    /// Bit i set = counter (highest - i) was seen.
    seen: u64,
}

impl ReplayWindow {
    pub fn accept(&mut self, counter: u64) -> bool {
        match self.highest {
            None => {
                self.highest = Some(counter);
                self.seen = 1;
                true
            }
            Some(h) if counter > h => {
                let shift = counter - h;
                self.seen = if shift >= 64 { 0 } else { self.seen << shift };
                self.seen |= 1;
                self.highest = Some(counter);
                true
            }
            Some(h) => {
                let back = h - counter;
                if back >= 64 {
                    return false;
                }
                let bit = 1u64 << back;
                if self.seen & bit != 0 {
                    return false;
                }
                self.seen |= bit;
                true
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Pairing codes

/// 32 symbols without look-alikes (no I, O, 0, 1), so 5 bits per character.
pub const PAIRING_ALPHABET: &[u8; 32] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
pub const PAIRING_CODE_LEN: usize = 16; // 80 bits

/// Turns 10 random bytes into a 16-character pairing code.
pub fn pairing_code_from_random(bytes: [u8; 10]) -> String {
    let mut acc: u128 = 0;
    for b in bytes {
        acc = (acc << 8) | b as u128;
    }
    (0..PAIRING_CODE_LEN)
        .rev()
        .map(|i| PAIRING_ALPHABET[((acc >> (i * 5)) & 31) as usize] as char)
        .collect()
}

/// Accepts what a person types: any case, spaces or dashes between groups.
/// Returns the canonical 16-character code, or `None` if it can't be one.
pub fn normalize_pairing_code(input: &str) -> Option<String> {
    let code: String = input
        .chars()
        .filter(|c| !matches!(c, '-' | ' ' | '\t'))
        .map(|c| c.to_ascii_uppercase())
        .collect();
    (code.len() == PAIRING_CODE_LEN && code.bytes().all(|b| PAIRING_ALPHABET.contains(&b))).then_some(code)
}

/// "ABCD-EFGH-JKLM-NPQR", for showing to people.
pub fn format_pairing_code(code: &str) -> String {
    code.as_bytes()
        .chunks(4)
        .map(|c| std::str::from_utf8(c).unwrap_or(""))
        .collect::<Vec<_>>()
        .join("-")
}

pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn from_hex<const N: usize>(s: &str) -> Option<[u8; N]> {
    if s.len() != N * 2 {
        return None;
    }
    let mut out = [0u8; N];
    for (i, chunk) in s.as_bytes().chunks(2).enumerate() {
        out[i] = u8::from_str_radix(std::str::from_utf8(chunk).ok()?, 16).ok()?;
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn test_keys() -> SessionKeys {
        derive_session_keys(KeyPurpose::Connect, &[7u8; 32], &[1u8; 16], &[2u8; 16], &[3u8; 16])
    }

    #[test]
    fn key_derivation_is_deterministic_and_purpose_bound() {
        let a = test_keys();
        assert_eq!(a, test_keys());
        let pair = derive_session_keys(KeyPurpose::Pair, &[7u8; 32], &[1u8; 16], &[2u8; 16], &[3u8; 16]);
        assert_ne!(a.c2s_tcp, pair.c2s_tcp);
        let other_nonce = derive_session_keys(KeyPurpose::Connect, &[7u8; 32], &[9u8; 16], &[2u8; 16], &[3u8; 16]);
        assert_ne!(a.c2s_tcp, other_nonce.c2s_tcp);
        assert_ne!(a.c2s_tcp, a.s2c_tcp);
        assert_ne!(a.c2s_tcp, a.c2s_udp);
    }

    /// Fixed vectors so the Kotlin implementation can be checked byte for byte.
    #[test]
    fn known_vectors() {
        let k = test_keys();
        assert_eq!(hex(&k.c2s_tcp), KNOWN_C2S_TCP);
        let mut c = FrameCipher::client_to_server(&k);
        assert_eq!(hex(&c.seal(b"hello")), KNOWN_FRAME0);
        assert_eq!(hex(&c.seal(b"hello")), KNOWN_FRAME1);
        let d = DatagramCipher::new(&k);
        assert_eq!(hex(&d.seal(5, b"hdr", b"move")), KNOWN_DATAGRAM);
        let p = derive_session_keys(KeyPurpose::Pair, b"ABCDEFGHJKLMNPQR", &[1u8; 16], &[2u8; 16], &[3u8; 16]);
        assert_eq!(hex(&p.s2c_tcp), KNOWN_PAIR_S2C);
    }
    pub(crate) const KNOWN_C2S_TCP: &str = "3bda3ae589e56dd7e6be160162db2fbf514d4083a8739768a8ab8870d7ec1536";
    pub(crate) const KNOWN_FRAME0: &str = "226d5224a4d10151bd257b81b3dde94d5873f82adb";
    pub(crate) const KNOWN_FRAME1: &str = "73f1d2d80cf724e177a5cd0a75675f4936ea023786";
    pub(crate) const KNOWN_DATAGRAM: &str = "b51cf270b38b247211e9c59baa98b0a6089d5162";
    pub(crate) const KNOWN_PAIR_S2C: &str = "e049e98814cfd3b4ac685e5c6dd3f567a36de92f8839dd4f4e7819e5581e2ed2";

    #[test]
    fn frames_round_trip_in_order_and_reject_tampering() {
        let k = test_keys();
        let mut tx = FrameCipher::client_to_server(&k);
        let mut rx = FrameCipher::client_to_server(&k);
        let f0 = tx.seal(b"one");
        let f1 = tx.seal(b"two");
        assert_eq!(rx.open(&f0).unwrap(), b"one");
        assert_eq!(rx.open(&f1).unwrap(), b"two");
        // Replaying an old frame fails (counter moved on).
        assert_eq!(rx.open(&f0), Err(CryptoError));

        let mut rx2 = FrameCipher::client_to_server(&k);
        let mut bad = tx.seal(b"three");
        bad[0] ^= 1;
        assert_eq!(rx2.open(&bad), Err(CryptoError));
        // Other direction's key can't read it.
        let mut wrong = FrameCipher::server_to_client(&k);
        let mut tx3 = FrameCipher::client_to_server(&k);
        assert_eq!(wrong.open(&tx3.seal(b"x")), Err(CryptoError));
    }

    #[test]
    fn datagrams_authenticate_their_header() {
        let d = DatagramCipher::new(&test_keys());
        let ct = d.seal(9, b"header", b"payload");
        assert_eq!(d.open(9, b"header", &ct).unwrap(), b"payload");
        assert_eq!(d.open(9, b"HEADER", &ct), Err(CryptoError));
        assert_eq!(d.open(10, b"header", &ct), Err(CryptoError));
    }

    #[test]
    fn replay_window() {
        let mut w = ReplayWindow::default();
        assert!(w.accept(10));
        assert!(!w.accept(10));
        assert!(w.accept(12));
        assert!(w.accept(11)); // late but new
        assert!(!w.accept(11));
        assert!(w.accept(100));
        assert!(!w.accept(36)); // more than 64 behind
        assert!(w.accept(37));
        assert!(w.accept(200)); // big jump clears the window
        assert!(w.accept(199));
    }

    #[test]
    fn pairing_codes() {
        let code = pairing_code_from_random([0xFF; 10]);
        assert_eq!(code, "9999999999999999");
        let code = pairing_code_from_random([0; 10]);
        assert_eq!(code, "AAAAAAAAAAAAAAAA");
        let code = pairing_code_from_random([0x12, 0x34, 0x56, 0x78, 0x9A, 0xBC, 0xDE, 0xF0, 0x11, 0x22]);
        assert_eq!(code.len(), 16);
        assert_eq!(normalize_pairing_code(&format_pairing_code(&code).to_lowercase()), Some(code.clone()));
        assert_eq!(normalize_pairing_code(" abcd efgh-jkLM-npqr "), Some("ABCDEFGHJKLMNPQR".into()));
        assert_eq!(normalize_pairing_code("ABCD-EFGH-JKLM-NPQ"), None); // too short
        assert_eq!(normalize_pairing_code("ABCD-EFGH-JKLM-NPQ0"), None); // 0 isn't in the alphabet
        assert_eq!(format_pairing_code("ABCDEFGHJKLMNPQR"), "ABCD-EFGH-JKLM-NPQR");
    }

    #[test]
    fn hex_round_trip() {
        let id: Id = [0xAB; 16];
        assert_eq!(from_hex::<16>(&hex(&id)), Some(id));
        assert_eq!(from_hex::<16>("zz"), None);
    }
}

