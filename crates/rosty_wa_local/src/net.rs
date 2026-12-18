//! The network of the local device, pure Rust like `rosty_wa_client` (rustls with the graviola provider), so the
//! Android build needs no C toolchain: whatsapp-rust's own tokio transport and ureq client pull in `ring`.
//!
//! * [`WsFactory`]: the chat socket, `wss://web.whatsapp.com/ws/chat` with WhatsApp Web's `Origin`, over
//!   tokio-tungstenite.
//! * [`HttpClient`]: ureq for what the library fetches itself (its version check, media connections), and
//!   [`download_picture`] for profile pictures, only from WhatsApp's picture hosts.

use std::sync::Arc;
use std::time::Duration;

use async_trait::async_trait;
use bytes::Bytes;
use futures::stream::{SplitSink, SplitStream};
use futures::{SinkExt as _, StreamExt as _};
use rustls::crypto::CryptoProvider;
use rustls::{ClientConfig, RootCertStore};
use tokio::net::TcpStream;
use tokio::sync::{Mutex, watch};
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::tungstenite::client::IntoClientRequest as _;
use tokio_tungstenite::tungstenite::http::HeaderValue;
use tokio_tungstenite::{
    Connector, MaybeTlsStream, WebSocketStream, connect_async_tls_with_config,
};
use ureq::Agent;
use ureq::tls::{RootCerts, TlsConfig, TlsProvider};
use whatsapp_rust::wacore::net::{
    DisconnectReason, HttpRequest, HttpResponse, Transport, TransportEvent, TransportFactory,
    WHATSAPP_WEB_ORIGIN, WHATSAPP_WEB_WS_URL,
};

use crate::Error;

/// Largest picture accepted (full pictures are about 100 KiB).
pub const MAX_PICTURE_BYTES: u64 = 4 * 1024 * 1024;
const HTTP_TIMEOUT: Duration = Duration::from_secs(30);
const EVENTS: usize = 64;
/// Hosts profile pictures are served from.
const PICTURE_HOSTS: [&str; 2] = [".whatsapp.net", ".fbcdn.net"];

fn provider() -> Arc<CryptoProvider> {
    Arc::new(rustls_graviola::default_provider())
}

fn tls_config(extra_roots_pem: Option<&[u8]>) -> Result<Arc<ClientConfig>, Error> {
    use rustls::pki_types::CertificateDer;
    use rustls::pki_types::pem::PemObject as _;
    let mut roots = RootCertStore {
        roots: webpki_roots::TLS_SERVER_ROOTS.to_vec(),
    };
    if let Some(pem) = extra_roots_pem {
        for cert in CertificateDer::pem_slice_iter(pem) {
            let cert = cert.map_err(|e| Error::Network(format!("extra root: {e}")))?;
            roots
                .add(cert)
                .map_err(|e| Error::Network(format!("extra root: {e}")))?;
        }
    }
    let config = ClientConfig::builder_with_provider(provider())
        .with_safe_default_protocol_versions()
        .map_err(|e| Error::Network(format!("TLS: {e}")))?
        .with_root_certificates(roots)
        .with_no_client_auth();
    Ok(Arc::new(config))
}

fn agent(max_redirects: u32) -> Agent {
    let tls = TlsConfig::builder()
        .provider(TlsProvider::Rustls)
        .unversioned_rustls_crypto_provider(provider())
        .root_certs(RootCerts::WebPki)
        .build();
    Agent::config_builder()
        .tls_config(tls)
        .http_status_as_error(false)
        .timeout_global(Some(HTTP_TIMEOUT))
        .max_redirects(max_redirects)
        .build()
        .into()
}

type Ws = WebSocketStream<MaybeTlsStream<TcpStream>>;

struct WsTransport {
    sink: Mutex<Option<SplitSink<Ws, Message>>>,
    shutdown: watch::Sender<bool>,
}

#[async_trait]
impl Transport for WsTransport {
    async fn send(&self, data: Bytes) -> Result<(), whatsapp_rust::anyhow::Error> {
        let mut guard = self.sink.lock().await;
        let sink = guard
            .as_mut()
            .ok_or_else(|| whatsapp_rust::anyhow::anyhow!("socket is closed"))?;
        sink.send(Message::binary(data))
            .await
            .map_err(|e| whatsapp_rust::anyhow::anyhow!("WebSocket send error: {e}"))
    }

    async fn disconnect(&self) {
        let _ = self.shutdown.send(true);
        if let Some(mut sink) = self.sink.lock().await.take() {
            let _ = sink.close().await;
        }
    }
}

async fn read_pump(
    mut stream: SplitStream<Ws>,
    tx: async_channel::Sender<TransportEvent>,
    mut shutdown: watch::Receiver<bool>,
) {
    let reason = loop {
        tokio::select! {
            biased;
            _ = shutdown.changed() => break DisconnectReason::Unknown,
            next = stream.next() => match next {
                Some(Ok(Message::Binary(payload))) => {
                    if tx.send(TransportEvent::DataReceived(payload)).await.is_err() {
                        break DisconnectReason::Unknown;
                    }
                }
                Some(Ok(Message::Close(frame))) => {
                    break DisconnectReason::ServerClose {
                        code: frame.as_ref().map(|f| u16::from(f.code)),
                        reason: frame.map(|f| f.reason.to_string()).unwrap_or_default(),
                    };
                }
                Some(Ok(_)) => {}
                Some(Err(e)) => break DisconnectReason::ReadError(e.to_string()),
                None => break DisconnectReason::StreamEnded,
            },
        }
    };
    let _ = tx.send(TransportEvent::Disconnected(reason)).await;
}

/// The chat socket.
#[derive(Debug)]
pub struct WsFactory {
    tls: Arc<ClientConfig>,
}

impl WsFactory {
    /// `extra_roots_pem`: more trusted roots, for a test proxy only; the apps pass none.
    pub fn new(extra_roots_pem: Option<&[u8]>) -> Result<Self, Error> {
        Ok(Self {
            tls: tls_config(extra_roots_pem)?,
        })
    }
}

#[async_trait]
impl TransportFactory for WsFactory {
    async fn create_transport(
        &self,
    ) -> Result<
        (Arc<dyn Transport>, async_channel::Receiver<TransportEvent>),
        whatsapp_rust::anyhow::Error,
    > {
        let mut request = WHATSAPP_WEB_WS_URL.into_client_request()?;
        request
            .headers_mut()
            .insert("Origin", HeaderValue::from_static(WHATSAPP_WEB_ORIGIN));
        let (ws, _) = connect_async_tls_with_config(
            request,
            None,
            false,
            Some(Connector::Rustls(Arc::clone(&self.tls))),
        )
        .await
        .map_err(|e| {
            log::warn!(target: crate::LOG, "ws_connect_failed error={e}");
            whatsapp_rust::anyhow::anyhow!("WebSocket connect failed: {e}")
        })?;
        let (sink, stream) = ws.split();
        let (tx, rx) = async_channel::bounded(EVENTS);
        let (shutdown, watch_rx) = watch::channel(false);
        let _ = tx.try_send(TransportEvent::Connected);
        tokio::spawn(read_pump(stream, tx, watch_rx));
        let transport = Arc::new(WsTransport {
            sink: Mutex::new(Some(sink)),
            shutdown,
        });
        Ok((transport, rx))
    }
}

/// The library's HTTP client. Every status is an answer (see the trait's contract); only a failed exchange is an
/// error.
pub struct HttpClient {
    agent: Agent,
}

impl std::fmt::Debug for HttpClient {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("HttpClient")
    }
}

impl HttpClient {
    pub fn new() -> Self {
        Self { agent: agent(5) }
    }

    fn execute_blocking(
        agent: &Agent,
        request: HttpRequest,
    ) -> whatsapp_rust::anyhow::Result<HttpResponse> {
        let mut builder = ureq::http::Request::builder()
            .method(request.method.as_str())
            .uri(request.url.as_str());
        for (name, value) in &request.headers {
            builder = builder.header(name.as_str(), value.as_str());
        }
        let body = request.body.map(|b| b.to_vec()).unwrap_or_default();
        let req = builder.body(body)?;
        let mut response = agent.run(req)?;
        let status_code = response.status().as_u16();
        let body = response
            .body_mut()
            .with_config()
            .limit(64 * 1024 * 1024)
            .read_to_vec()?;
        Ok(HttpResponse { status_code, body })
    }
}

impl Default for HttpClient {
    fn default() -> Self {
        Self::new()
    }
}

#[async_trait]
impl whatsapp_rust::wacore::net::HttpClient for HttpClient {
    async fn execute(&self, request: HttpRequest) -> whatsapp_rust::anyhow::Result<HttpResponse> {
        let agent = self.agent.clone();
        tokio::task::spawn_blocking(move || Self::execute_blocking(&agent, request)).await?
    }
}

/// True for an `https` URL on one of WhatsApp's picture hosts.
pub fn picture_url_allowed(url: &str) -> bool {
    let Ok(uri) = url.parse::<ureq::http::Uri>() else {
        return false;
    };
    let host = uri.host().unwrap_or("").to_ascii_lowercase();
    uri.scheme_str() == Some("https")
        && uri.port().is_none()
        && PICTURE_HOSTS.iter().any(|s| host.ends_with(s))
}

/// Downloads a profile picture. Blocking: run it on a blocking thread.
pub fn download_picture(url: &str) -> Result<Vec<u8>, Error> {
    if !picture_url_allowed(url) {
        return Err(Error::Network(
            "refusing a picture URL off WhatsApp's hosts".into(),
        ));
    }
    let mut response = agent(0)
        .get(url)
        .call()
        .map_err(|e| Error::Network(format!("picture download failed: {e}")))?;
    let status = response.status().as_u16();
    if status != 200 {
        return Err(Error::Network(format!(
            "picture download answered {status}"
        )));
    }
    response
        .body_mut()
        .with_config()
        .limit(MAX_PICTURE_BYTES)
        .read_to_vec()
        .map_err(|e| Error::Network(format!("picture download failed: {e}")))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tls_and_agents_build() {
        assert!(
            !tls_config(None)
                .unwrap()
                .crypto_provider()
                .cipher_suites
                .is_empty()
        );
        let _ = HttpClient::new();
        let _ = WsFactory::new(None).unwrap();
    }

    #[test]
    fn only_whatsapp_picture_hosts_over_https() {
        assert!(picture_url_allowed(
            "https://pps.whatsapp.net/v/t61/1_n.jpg?x=1"
        ));
        assert!(picture_url_allowed("https://scontent.xx.fbcdn.net/a.jpg"));
        for bad in [
            "http://pps.whatsapp.net/a.jpg",
            "https://pps.whatsapp.net:8443/a.jpg",
            "https://evil.example/a.jpg",
            "https://whatsapp.net.evil.example/a.jpg",
            "not a url",
        ] {
            assert!(!picture_url_allowed(bad), "{bad}");
        }
    }
}
