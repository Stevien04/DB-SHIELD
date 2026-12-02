//! Enlace HTTPS **saliente** con db-shield.lat. Lo usan las tres piezas que corren en la
//! infraestructura del usuario: el agente en su nube, la extensión dentro de su PostgreSQL
//! y el plugin dentro de su MySQL. Nadie se conecta hacia el usuario; él avisa.
//!
//! - `GET  /api/v1/agents/uplink/config`    → qué base(s) protege esta clave (y rutas, si es agente);
//! - `POST /api/v1/agents/uplink/events`    → eventos de `pending-history/` (sin SQL);
//! - `POST /api/v1/agents/uplink/heartbeat` → latido y estado.
//!
//! Se autentica con `X-Agent-Key: dba_...`. Los eventos se escriben primero en disco; si
//! db-shield.lat no responde, se acumulan y se envían al volver.

use serde_json::{json, Value};
use std::fs;
use std::hash::{BuildHasher, Hasher};
use std::io::BufReader;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, Instant};

/// Espera máxima entre reintentos cuando db-shield.lat no responde o rechaza la clave.
pub const MAX_BACKOFF: Duration = Duration::from_secs(300);

/// Espera creciente entre reintentos: 4 s, 8 s, 16 s… hasta 5 min, con ±20 % al azar para que
/// muchas bases mal configuradas (por ejemplo con una clave revocada) no golpeen el panel a la
/// vez. Un intento correcto la reinicia. Mientras tanto los eventos se quedan en disco.
#[derive(Debug)]
pub struct Backoff {
    failures: u32,
    next: Instant,
}

impl Default for Backoff {
    fn default() -> Self {
        Backoff { failures: 0, next: Instant::now() }
    }
}

impl Backoff {
    pub fn new() -> Self {
        Self::default()
    }

    /// ¿Ya se puede volver a llamar al panel?
    pub fn ready(&self) -> bool {
        Instant::now() >= self.next
    }

    /// Fallos seguidos desde el último intento correcto.
    pub fn failures(&self) -> u32 {
        self.failures
    }

    pub fn success(&mut self) {
        self.failures = 0;
        self.next = Instant::now();
    }

    /// Registra un fallo y devuelve cuánto hay que esperar antes del siguiente intento.
    pub fn failure(&mut self) -> Duration {
        self.failures = self.failures.saturating_add(1);
        let wait = backoff_delay(self.failures, random_unit());
        self.next = Instant::now() + wait;
        wait
    }
}

/// `2 s · 2^fallos` (máximo 5 min) multiplicado por un factor entre 0,8 y 1,2 que sale de `unit`
/// (un número entre 0 y 1).
pub fn backoff_delay(failures: u32, unit: f64) -> Duration {
    let base = Duration::from_secs(2u64 << failures.clamp(1, 10)).min(MAX_BACKOFF);
    base.mul_f64(0.8 + 0.4 * unit.clamp(0.0, 1.0))
}

/// Número al azar entre 0 y 1 sin dependencias: `RandomState` trae claves aleatorias.
fn random_unit() -> f64 {
    let mut hasher = std::collections::hash_map::RandomState::new().build_hasher();
    hasher.write_u128(Instant::now().elapsed().as_nanos());
    (hasher.finish() >> 11) as f64 / (1u64 << 53) as f64
}

/// Eventos por lote.
pub const BATCH: usize = 200;
/// Máximo de eventos esperando envío; al llegar, quien escribe decide (el agente falla cerrado).
pub const MAX_PENDING: usize = 10_000;

pub struct Uplink {
    base: String,
    key: String,
    http: ureq::Agent,
}

/// Resultado de un envío de eventos.
#[derive(Debug, Default, PartialEq, Eq)]
pub struct Upload {
    pub accepted: usize,
    pub rejected: usize,
}

impl Uplink {
    /// `allow_http` solo para pruebas locales.
    pub fn new(base: &str, key: &str, ca_file: Option<&str>, allow_http: bool) -> Result<Uplink, String> {
        let base = base.trim().trim_end_matches('/').to_string();
        let key = key.trim().to_string();
        if !key.starts_with("dba_") || key.len() != 47 {
            return Err("la clave no tiene el formato dba_...".into());
        }
        if !base.starts_with("https://") && !(allow_http && base.starts_with("http://")) {
            return Err("la URL de DB-Shield debe ser https://".into());
        }
        let tls = tls_config(ca_file)?;
        let http = ureq::AgentBuilder::new()
            .tls_config(Arc::new(tls))
            .timeout_connect(Duration::from_secs(5))
            .timeout(Duration::from_secs(10))
            .user_agent(concat!("dbshield/", env!("CARGO_PKG_VERSION")))
            .build();
        Ok(Uplink { base, key, http })
    }

    /// Lee `DBSHIELD_CONTROL_URL`, `DBSHIELD_AGENT_KEY`, `DBSHIELD_CONTROL_CA_FILE` y
    /// `DBSHIELD_CONTROL_ALLOW_HTTP`. `None` si no hay URL.
    pub fn from_env() -> Result<Option<Uplink>, String> {
        let base = std::env::var("DBSHIELD_CONTROL_URL").unwrap_or_default();
        if base.trim().is_empty() {
            return Ok(None);
        }
        let key = std::env::var("DBSHIELD_AGENT_KEY").map_err(|_| "Falta DBSHIELD_AGENT_KEY".to_string())?;
        let ca = std::env::var("DBSHIELD_CONTROL_CA_FILE").ok();
        let allow_http = std::env::var("DBSHIELD_CONTROL_ALLOW_HTTP").is_ok_and(|v| v == "1");
        Uplink::new(&base, &key, ca.as_deref(), allow_http).map(Some)
    }

    pub fn get(&self, path: &str) -> Result<Value, String> {
        read(self.http.get(&format!("{}{path}", self.base)).set("X-Agent-Key", &self.key).call())
    }

    pub fn post(&self, path: &str, body: &Value) -> Result<Value, String> {
        read(
            self.http
                .post(&format!("{}{path}", self.base))
                .set("X-Agent-Key", &self.key)
                .set("Content-Type", "application/json")
                .send_string(&body.to_string()),
        )
    }

    pub fn config(&self) -> Result<Value, String> {
        self.get("/api/v1/agents/uplink/config")
    }

    pub fn heartbeat(&self, body: &Value) -> Result<(), String> {
        self.post("/api/v1/agents/uplink/heartbeat", body).map(|_| ())
    }

    /// Envía los eventos pendientes de `dir/pending-history`. Con `connection` se marca cada
    /// evento con esa conexión (la extensión y el plugin protegen una sola base y no la
    /// conocen por sí mismos). Borra los aceptados y los rechazados.
    pub fn upload_events(&self, dir: &Path, connection: Option<i64>) -> Result<Upload, String> {
        let mut total = Upload::default();
        for chunk in pending(dir).chunks(BATCH) {
            let mut events: Vec<(PathBuf, Value)> = Vec::new();
            for path in chunk {
                let Ok(text) = fs::read_to_string(path) else { continue };
                match serde_json::from_str::<Value>(&text) {
                    Ok(mut event) => {
                        if let (Some(id), true) = (connection, event.get("connectionId").is_none_or(Value::is_null)) {
                            event["connectionId"] = json!(id);
                        }
                        events.push((path.clone(), event));
                    }
                    // Un archivo corrupto nunca se podrá enviar: se descarta.
                    Err(_) => {
                        let _ = fs::remove_file(path);
                    }
                }
            }
            if events.is_empty() {
                continue;
            }
            let body = json!({ "events": events.iter().map(|(_, v)| v.clone()).collect::<Vec<_>>() });
            let answer = self.post("/api/v1/agents/uplink/events", &body)?;
            let list = |k: &str| -> Vec<String> {
                answer.get(k).and_then(Value::as_array).into_iter().flatten().filter_map(Value::as_str).map(str::to_string).collect()
            };
            let (accepted, rejected) = (list("accepted"), list("rejected"));
            total.accepted += accepted.len();
            total.rejected += rejected.len();
            for (path, event) in &events {
                if event.get("id").and_then(Value::as_str).is_some_and(|id| accepted.iter().chain(&rejected).any(|d| d == id)) {
                    let _ = fs::remove_file(path);
                }
            }
        }
        Ok(total)
    }
}

/// Conexiones que protege esta clave, según `config` (`connections`, o las rutas del agente).
pub fn connection_ids(config: &Value) -> Vec<i64> {
    let from = |key: &str, field: &str| -> Vec<i64> {
        config.get(key).and_then(Value::as_array).into_iter().flatten().filter_map(|c| c.get(field).and_then(Value::as_i64)).collect()
    };
    let mut ids = from("connections", "id");
    if ids.is_empty() {
        ids = from("routes", "id");
    }
    ids
}

/// Archivos `.json` pendientes, del más antiguo al más nuevo (los nombres son UUID: orden estable).
pub fn pending(dir: &Path) -> Vec<PathBuf> {
    let mut files: Vec<(std::time::SystemTime, PathBuf)> = fs::read_dir(dir.join("pending-history"))
        .map(|entries| {
            entries
                .filter_map(Result::ok)
                .map(|e| e.path())
                .filter(|p| p.extension().is_some_and(|x| x == "json"))
                .map(|p| (fs::metadata(&p).and_then(|m| m.modified()).unwrap_or(std::time::UNIX_EPOCH), p))
                .collect()
        })
        .unwrap_or_default();
    files.sort();
    files.into_iter().map(|(_, p)| p).collect()
}

fn read(response: Result<ureq::Response, ureq::Error>) -> Result<Value, String> {
    match response {
        Ok(r) => r.into_string().map_err(|e| e.to_string()).and_then(|t| serde_json::from_str(&t).map_err(|e| e.to_string())),
        Err(ureq::Error::Status(code, _)) => Err(format!("HTTP {code}")),
        Err(error) => Err(error.kind().to_string()),
    }
}

fn tls_config(ca_file: Option<&str>) -> Result<rustls::ClientConfig, String> {
    let mut roots = rustls::RootCertStore::empty();
    match ca_file.filter(|f| !f.is_empty()) {
        Some(file) => {
            let pem = fs::read(file).map_err(|e| format!("No se pudo leer {file}: {e}"))?;
            for cert in rustls_pemfile::certs(&mut BufReader::new(pem.as_slice())) {
                roots.add(cert.map_err(|e| e.to_string())?).map_err(|e| e.to_string())?;
            }
        }
        None => roots.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned()),
    }
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    Ok(rustls::ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(|e| e.to_string())?
        .with_root_certificates(roots)
        .with_no_client_auth())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_url_and_key() {
        let key = format!("dba_{}", "A".repeat(43));
        assert!(Uplink::new("http://x", &key, None, false).is_err());
        assert!(Uplink::new("http://x", &key, None, true).is_ok());
        assert!(Uplink::new("https://db-shield.lat", &key, None, false).is_ok());
        assert!(Uplink::new("https://db-shield.lat", "otra", None, false).is_err());
    }

    #[test]
    fn backoff_grows_and_is_capped() {
        // Sin azar (factor 1,0): 4, 8, 16, 32, 64, 128, 256 y luego 300 s.
        let secs: Vec<u64> = (1..=10).map(|f| backoff_delay(f, 0.5).as_secs()).collect();
        assert_eq!(secs, vec![4, 8, 16, 32, 64, 128, 256, 300, 300, 300]);
        assert_eq!(backoff_delay(u32::MAX, 0.5), MAX_BACKOFF);
        // El azar queda entre el 80 % y el 120 %.
        assert_eq!(backoff_delay(3, 0.0), Duration::from_millis(12_800));
        assert_eq!(backoff_delay(3, 1.0), Duration::from_millis(19_200));
        assert_eq!(backoff_delay(9, 1.0), Duration::from_secs(360));
    }

    #[test]
    fn backoff_resets_on_success() {
        let mut b = Backoff::new();
        assert!(b.ready());
        let first = b.failure();
        assert!(!b.ready() && b.failures() == 1);
        assert!(first >= Duration::from_millis(3_200) && first <= Duration::from_millis(4_800));
        b.failure();
        assert_eq!(b.failures(), 2);
        b.success();
        assert!(b.ready() && b.failures() == 0);
        for _ in 0..50 {
            let w = b.failure();
            assert!(w <= MAX_BACKOFF.mul_f64(1.2));
        }
    }

    #[test]
    fn connection_ids_from_config() {
        assert_eq!(connection_ids(&json!({"connections": [{"id": 7}], "routes": []})), vec![7]);
        assert_eq!(connection_ids(&json!({"routes": [{"id": 3}, {"id": 4}]})), vec![3, 4]);
        assert!(connection_ids(&json!({})).is_empty());
    }
}
