//! Process-wide TLS provider.
//!
//! Every HTTPS client in the app, including the ones jellyfin-client builds, uses rustls through
//! reqwest. Installing aws-lc-rs as the default provider gives them the post-quantum hybrid key
//! exchange X25519MLKEM768 first, with X25519 kept for servers that do not support it. reqwest
//! picks up the installed default when a client is built, so this runs before any client exists.

use std::sync::Once;

pub(crate) fn install_crypto_provider() {
    static INSTALL: Once = Once::new();
    INSTALL.call_once(|| {
        // Keep a provider some other code installed first rather than panic.
        let _ = rustls::crypto::aws_lc_rs::default_provider().install_default();
    });
}

#[cfg(test)]
mod tests {
    #[test]
    fn default_provider_prefers_post_quantum_key_exchange() {
        super::install_crypto_provider();
        let provider = rustls::crypto::CryptoProvider::get_default().expect("provider installed");
        let groups: Vec<_> = provider
            .kx_groups
            .iter()
            .map(|group| group.name())
            .collect();
        assert_eq!(groups.first(), Some(&rustls::NamedGroup::X25519MLKEM768));
        assert!(groups.contains(&rustls::NamedGroup::X25519));
    }
}
