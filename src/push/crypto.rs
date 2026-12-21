//! Web Push message encryption (RFC 8291, `aes128gcm` from RFC 8188) and the
//! VAPID sender identity (RFC 8292).

use aes_gcm::aead::{Aead, KeyInit};
use aes_gcm::Aes128Gcm;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use hkdf::Hkdf;
use p256::ecdsa::signature::Signer;
use p256::ecdsa::{Signature, SigningKey};
use p256::elliptic_curve::sec1::ToSec1Point;
use p256::{PublicKey, SecretKey};
use rand::RngExt;
use sha2::Sha256;

use crate::error::{Error, Result};

pub const SALT_LEN: usize = 16;
/// The auth secret a receiver makes beside its key pair.
pub const AUTH_LEN: usize = 16;
/// How long a VAPID token stays good. RFC 8292 allows at most 24 hours.
pub const VAPID_LIFETIME_S: i64 = 12 * 60 * 60;
/// The record size in the `aes128gcm` header. Every message is one record.
const RECORD_SIZE: u32 = 4096;
const PUBLIC_KEY_LEN: usize = 65;
const KEY_LEN: usize = 16;
const NONCE_LEN: usize = 12;
const TAG_LEN: usize = 16;
const HEADER_LEN: usize = SALT_LEN + 4 + 1 + PUBLIC_KEY_LEN;
/// Ends the plaintext of the last (and only) record.
const LAST_RECORD: u8 = 2;
const KEY_INFO: &[u8] = b"WebPush: info\0";
const CEK_INFO: &[u8] = b"Content-Encoding: aes128gcm\0";
const NONCE_INFO: &[u8] = b"Content-Encoding: nonce\0";
const JWT_HEADER: &str = r#"{"typ":"JWT","alg":"ES256"}"#;

/// The bytes of an `aes128gcm` body for the receiver with this public key
/// (`p256dh`) and auth secret. A new sender key and salt each time.
pub fn encrypt(ua_public: &[u8], auth: &[u8], plaintext: &[u8]) -> Result<Vec<u8>> {
    let mut salt = [0u8; SALT_LEN];
    rand::rng().fill(&mut salt);
    encrypt_with(
        &random_secret().to_bytes(),
        salt,
        ua_public,
        auth,
        plaintext,
    )
}

/// Whether `encrypt` can use this as a receiver's `p256dh`: an uncompressed
/// point on P-256.
pub fn is_receiver_key(key: &[u8]) -> bool {
    key.len() == PUBLIC_KEY_LEN && PublicKey::from_sec1_bytes(key).is_ok()
}

/// How many bytes `encrypt` makes of a plaintext this long.
pub fn encrypted_len(plaintext_len: usize) -> usize {
    HEADER_LEN + plaintext_len + 1 + TAG_LEN
}

fn encrypt_with(
    sender: &[u8],
    salt: [u8; SALT_LEN],
    ua_public: &[u8],
    auth: &[u8],
    plaintext: &[u8],
) -> Result<Vec<u8>> {
    let sender = SecretKey::from_slice(sender).map_err(|_| internal("sender key"))?;
    let receiver = PublicKey::from_sec1_bytes(ua_public)
        .map_err(|_| Error::Invalid("p256dh is not a P-256 public key".into()))?;
    let as_public = uncompressed(&sender.public_key());
    let shared = sender.diffie_hellman(&receiver);
    let (cek, nonce) = content_keys(
        shared.raw_secret_bytes(),
        auth,
        ua_public,
        &as_public,
        &salt,
    )?;
    let mut record = plaintext.to_vec();
    record.push(LAST_RECORD);
    let sealed = Aes128Gcm::new_from_slice(&cek)
        .map_err(|_| internal("content key"))?
        .encrypt(&nonce.into(), record.as_slice())
        .map_err(|_| internal("encryption"))?;
    let mut body = Vec::with_capacity(HEADER_LEN + sealed.len());
    body.extend_from_slice(&salt);
    body.extend_from_slice(&RECORD_SIZE.to_be_bytes());
    body.push(PUBLIC_KEY_LEN as u8);
    body.extend_from_slice(&as_public);
    body.extend_from_slice(&sealed);
    Ok(body)
}

/// RFC 8291 section 3.4: the content key and nonce from the shared secret.
fn content_keys(
    ecdh: &[u8],
    auth: &[u8],
    ua_public: &[u8],
    as_public: &[u8],
    salt: &[u8],
) -> Result<([u8; KEY_LEN], [u8; NONCE_LEN])> {
    let key_info = [KEY_INFO, ua_public, as_public].concat();
    let mut ikm = [0u8; 32];
    Hkdf::<Sha256>::new(Some(auth), ecdh)
        .expand(&key_info, &mut ikm)
        .map_err(|_| internal("key derivation"))?;
    let prk = Hkdf::<Sha256>::new(Some(salt), &ikm);
    let mut cek = [0u8; KEY_LEN];
    let mut nonce = [0u8; NONCE_LEN];
    prk.expand(CEK_INFO, &mut cek)
        .and_then(|()| prk.expand(NONCE_INFO, &mut nonce))
        .map_err(|_| internal("key derivation"))?;
    Ok((cek, nonce))
}

fn uncompressed(key: &PublicKey) -> Vec<u8> {
    key.to_sec1_point(false).as_bytes().to_vec()
}

fn random_secret() -> SecretKey {
    loop {
        let mut bytes = [0u8; 32];
        rand::rng().fill(&mut bytes);
        // Fails only for zero or a value past the curve order: about 2^-32.
        if let Ok(key) = SecretKey::from_slice(&bytes) {
            return key;
        }
    }
}

fn internal(what: &str) -> Error {
    Error::Internal(format!("web push {what} failed"))
}

/// The other end of a subscription: a browser or phone's key pair and auth
/// secret. The server never holds one; tests and tools use it to read what
/// the server sent.
pub struct Receiver {
    secret: SecretKey,
    pub auth: [u8; AUTH_LEN],
}

impl Receiver {
    pub fn generate() -> Receiver {
        let mut auth = [0u8; AUTH_LEN];
        rand::rng().fill(&mut auth);
        Receiver {
            secret: random_secret(),
            auth,
        }
    }

    /// The `p256dh` of the subscription: an uncompressed P-256 point.
    pub fn public_key(&self) -> Vec<u8> {
        uncompressed(&self.secret.public_key())
    }

    pub fn decrypt(&self, body: &[u8]) -> Result<Vec<u8>> {
        let bad = || Error::Invalid("not an aes128gcm web push body".into());
        if body.len() < HEADER_LEN + TAG_LEN || body[SALT_LEN + 4] as usize != PUBLIC_KEY_LEN {
            return Err(bad());
        }
        let (salt, rest) = body.split_at(SALT_LEN);
        let (as_public, sealed) = rest[5..].split_at(PUBLIC_KEY_LEN);
        let sender = PublicKey::from_sec1_bytes(as_public).map_err(|_| bad())?;
        let shared = self.secret.diffie_hellman(&sender);
        let (cek, nonce) = content_keys(
            shared.raw_secret_bytes(),
            &self.auth,
            &self.public_key(),
            as_public,
            salt,
        )?;
        let mut record = Aes128Gcm::new_from_slice(&cek)
            .map_err(|_| bad())?
            .decrypt(&nonce.into(), sealed)
            .map_err(|_| bad())?;
        match record.pop() {
            Some(LAST_RECORD) => Ok(record),
            _ => Err(bad()),
        }
    }
}

/// The server's VAPID key pair: it signs every push request, and browsers
/// subscribe with its public half.
pub struct Vapid {
    key: SigningKey,
    public_b64: String,
}

impl Vapid {
    pub fn generate() -> Vapid {
        Vapid::from_secret(&random_secret())
    }

    fn from_secret(secret: &SecretKey) -> Vapid {
        Vapid {
            key: SigningKey::from(secret),
            public_b64: URL_SAFE_NO_PAD.encode(uncompressed(&secret.public_key())),
        }
    }

    pub fn from_secret_b64(encoded: &str) -> Result<Vapid> {
        let bytes = URL_SAFE_NO_PAD
            .decode(encoded.trim())
            .map_err(|_| internal("VAPID key decoding"))?;
        let secret = SecretKey::from_slice(&bytes).map_err(|_| internal("VAPID key decoding"))?;
        Ok(Vapid::from_secret(&secret))
    }

    /// The private scalar, base64url: what the server keeps in its home.
    pub fn secret_b64(&self) -> String {
        URL_SAFE_NO_PAD.encode(self.key.to_bytes())
    }

    /// The public key, base64url of the uncompressed point: browsers pass it
    /// as `applicationServerKey`.
    pub fn public_key_b64(&self) -> &str {
        &self.public_b64
    }

    /// The `Authorization` header for a push to `endpoint`: a JWT for the
    /// endpoint's origin and the public key it verifies against.
    pub fn authorization(&self, endpoint: &str, now_ms: i64) -> Result<String> {
        let url = reqwest::Url::parse(endpoint)
            .map_err(|_| Error::Invalid(format!("endpoint {endpoint} is not a URL")))?;
        let mut claims = serde_json::json!({
            "aud": url.origin().ascii_serialization(),
            "exp": now_ms / 1000 + VAPID_LIFETIME_S,
        });
        if let Some(sub) = vapid_subject(std::env::var(crate::api::PUBLIC_URL_ENV).ok().as_deref())
        {
            claims["sub"] = serde_json::Value::String(sub);
        }
        let signed = format!(
            "{}.{}",
            URL_SAFE_NO_PAD.encode(JWT_HEADER),
            URL_SAFE_NO_PAD.encode(claims.to_string())
        );
        let signature: Signature = self.key.sign(signed.as_bytes());
        Ok(format!(
            "vapid t={signed}.{}, k={}",
            URL_SAFE_NO_PAD.encode(signature.to_bytes()),
            self.public_b64
        ))
    }
}

/// The VAPID `sub` (RFC 8292 §2.1): a contact for the push service. Apple's
/// service wants one. The instance's own https URL serves; without one the
/// claim is left out, which the other services accept.
fn vapid_subject(public_url: Option<&str>) -> Option<String> {
    let url = reqwest::Url::parse(public_url?.trim()).ok()?;
    (url.scheme() == "https").then(|| url.origin().ascii_serialization())
}

#[cfg(test)]
mod tests {
    use super::*;
    use base64::engine::general_purpose::URL_SAFE_NO_PAD;
    use base64::Engine;

    fn b64(s: &str) -> Vec<u8> {
        URL_SAFE_NO_PAD.decode(s).unwrap()
    }

    /// RFC 8291 section 5: the example message, byte for byte.
    #[test]
    fn encrypts_the_rfc_8291_example() {
        let sender = b64("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw");
        let ua_public = b64(
            "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4",
        );
        let auth = b64("BTBZMqHH6r4Tts7J_aSIgg");
        let salt: [u8; SALT_LEN] = b64("DGv6ra1nlYgDCS1FRnbzlw").try_into().unwrap();

        let body = encrypt_with(
            &sender,
            salt,
            &ua_public,
            &auth,
            b"When I grow up, I want to be a watermelon",
        )
        .unwrap();

        assert_eq!(
            URL_SAFE_NO_PAD.encode(body),
            "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN"
        );
    }

    #[test]
    fn the_receiver_decrypts_what_the_sender_encrypts() {
        let receiver = Receiver::generate();

        let body = encrypt(&receiver.public_key(), &receiver.auth, b"{\"v\":1}").unwrap();

        assert_eq!(receiver.decrypt(&body).unwrap(), b"{\"v\":1}");
    }

    #[test]
    fn a_receiver_key_that_is_not_a_p256_point_is_refused() {
        assert!(encrypt(&[4u8; 65], &[0u8; 16], b"x").is_err());
    }

    /// The JWT is ES256 over `header.claims`, signed by the key whose public half
    /// rides in `k`, for the endpoint's origin.
    #[test]
    fn a_vapid_header_verifies_against_its_own_public_key() {
        use p256::ecdsa::signature::Verifier;
        use p256::ecdsa::{Signature, VerifyingKey};

        let vapid = Vapid::generate();
        let header = vapid
            .authorization("https://push.example.test/p/abc?x=1", 1_000_000)
            .unwrap();

        let rest = header.strip_prefix("vapid t=").unwrap();
        let (jwt, k) = rest.split_once(", k=").unwrap();
        assert_eq!(k, vapid.public_key_b64());
        let (signed, sig) = jwt.rsplit_once('.').unwrap();
        let (head, claims) = signed.split_once('.').unwrap();
        let head: serde_json::Value = serde_json::from_slice(&b64(head)).unwrap();
        let claims: serde_json::Value = serde_json::from_slice(&b64(claims)).unwrap();
        assert_eq!(head["alg"], "ES256");
        assert_eq!(claims["aud"], "https://push.example.test");
        assert_eq!(claims["exp"], 1_000 + VAPID_LIFETIME_S);
        let key = VerifyingKey::from_sec1_bytes(&b64(k)).unwrap();
        let sig = Signature::from_slice(&b64(sig)).unwrap();
        assert!(key.verify(signed.as_bytes(), &sig).is_ok());
    }

    #[test]
    fn a_vapid_key_survives_its_own_encoding() {
        let vapid = Vapid::generate();

        let again = Vapid::from_secret_b64(&vapid.secret_b64()).unwrap();

        assert_eq!(again.public_key_b64(), vapid.public_key_b64());
    }

    #[test]
    fn the_vapid_subject_is_the_instance_https_origin_or_nothing() {
        assert_eq!(
            vapid_subject(Some("https://zk.example.test/some/path")),
            Some("https://zk.example.test".to_string())
        );
        assert_eq!(vapid_subject(Some("http://zk.example.test")), None);
        assert_eq!(vapid_subject(Some("not a url")), None);
        assert_eq!(vapid_subject(None), None);
    }
}
