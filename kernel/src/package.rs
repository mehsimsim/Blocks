//! Portable signature verification for Blocks v1 archives.

use ed25519_dalek::{Signature, VerifyingKey};

/// Verify the canonical package records with a raw Ed25519 public key and signature.
pub fn verify_key(public_key: &[u8], records: &[u8], signature: &[u8]) -> bool {
    if records.len() > 150_000 || !records.starts_with(b"blocks-package-v1\0") {
        return false;
    }
    let Ok(bytes) = public_key.try_into() else {
        return false;
    };
    let Ok(key) = VerifyingKey::from_bytes(bytes) else {
        return false;
    };
    let Ok(signature) = Signature::from_slice(signature) else {
        return false;
    };
    key.verify_strict(records, &signature).is_ok()
}
