//! Rutas hacia bases DBaaS (RDS, Azure, Cloud SQL, Neon, Supabase...).
//!
//! El backend escribe `routes.json`; el agente lo relee cada 2 s y abre o cierra un
//! puerto por ruta (15432-15463). Al quitar o cambiar una ruta se cortan también sus
//! conexiones abiertas.

use crate::session::serve;
use crate::Shared;
use serde_json::{json, Map, Value};
use std::collections::HashMap;
use std::io::BufReader;
use std::sync::atomic::Ordering;
use std::sync::Arc;
use std::time::Duration;
use tokio::net::TcpListener;
use tokio::task::{JoinHandle, JoinSet};
use tokio_rustls::rustls::{self, ClientConfig, RootCertStore};
use tokio_rustls::TlsConnector;

const MAX_ROUTES: usize = 32;
const PORTS: std::ops::RangeInclusive<u16> = 15432..=15463;

/// Protocolo de la base de destino.
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Protocol {
    Postgres,
    MySql,
}

pub struct Route {
    pub id: i64,
    pub protocol: Protocol,
    pub target_host: String,
    pub target_port: u16,
    pub database: String,
    pub user: String,
    pub tls: TlsConnector,
}

struct Active {
    config: Value,
    task: JoinHandle<()>,
}

pub async fn reconcile(shared: Arc<Shared>) {
    let path = shared.events.dir().join("routes.json");
    let mut active: HashMap<i64, Active> = HashMap::new();
    loop {
        let requested = read_routes(&path).unwrap_or_default();
        active.retain(|id, route| {
            let keep = requested.get(id) == Some(&route.config);
            if !keep {
                // Abortar la tarea cierra el puerto y, con su JoinSet, todas sus conexiones.
                route.task.abort();
            }
            keep
        });
        for (id, config) in requested {
            if active.contains_key(&id) {
                continue;
            }
            // Configuración inválida: no se publica el puerto ni se declara protección.
            if let Some(task) = start(&shared, id, &config).await {
                active.insert(id, Active { config, task });
            }
        }
        shared.metrics.active_routes.store(active.len(), Ordering::Relaxed);
        *shared.route_status.lock().unwrap_or_else(|e| e.into_inner()) = Value::Object(
            active
                .iter()
                .map(|(id, r)| {
                    (id.to_string(), json!({"listenPort": r.config["listenPort"], "revision": r.config["revision"], "engine": r.config.get("engine").cloned().unwrap_or(json!("postgresql"))}))
                })
                .collect::<Map<String, Value>>(),
        );
        tokio::time::sleep(Duration::from_secs(2)).await;
    }
}

fn read_routes(path: &std::path::Path) -> Option<HashMap<i64, Value>> {
    let text = std::fs::read_to_string(path).ok()?;
    let list: Vec<Value> = serde_json::from_str(&text).ok()?;
    if list.len() > MAX_ROUTES {
        return None;
    }
    list.into_iter().map(|item| Some((item.get("id")?.as_i64()?, item))).collect()
}

async fn start(shared: &Arc<Shared>, id: i64, config: &Value) -> Option<JoinHandle<()>> {
    let listen_port = u16::try_from(config.get("listenPort")?.as_i64()?).ok()?;
    let target_port = u16::try_from(config.get("targetPort")?.as_i64()?).ok()?;
    if !PORTS.contains(&listen_port) || target_port == 0 {
        return None;
    }
    let protocol = match config.get("engine").and_then(Value::as_str).unwrap_or("postgresql") {
        "postgresql" => Protocol::Postgres,
        "mysql" | "mariadb" => Protocol::MySql,
        _ => return None,
    };
    let route = Arc::new(Route {
        id,
        protocol,
        target_host: config.get("targetHost")?.as_str()?.to_string(),
        target_port,
        database: config.get("database")?.as_str()?.to_string(),
        user: config.get("user")?.as_str()?.to_string(),
        tls: TlsConnector::from(Arc::new(tls_config(config.get("sslCaPem").and_then(Value::as_str))?)),
    });
    let listener = TcpListener::bind(("0.0.0.0", listen_port)).await.ok()?;
    let shared = shared.clone();
    Some(tokio::spawn(async move {
        let mut connections = JoinSet::new();
        loop {
            tokio::select! {
                accepted = listener.accept() => {
                    if let Ok((stream, _)) = accepted {
                        match route.protocol {
                            Protocol::Postgres => connections.spawn(serve(stream, Some(route.clone()), shared.clone())),
                            Protocol::MySql => connections.spawn(crate::mysql::serve(stream, Some(route.clone()), shared.clone())),
                        };
                    }
                }
                Some(_) = connections.join_next(), if !connections.is_empty() => {}
            }
        }
    }))
}

/// Con `sslCaPem` solo se confía en esa CA (p. ej. el bundle de RDS); si no, en las CA públicas.
fn tls_config(ca_pem: Option<&str>) -> Option<ClientConfig> {
    let mut roots = RootCertStore::empty();
    match ca_pem.filter(|pem| !pem.trim().is_empty()) {
        Some(pem) => {
            for cert in rustls_pemfile::certs(&mut BufReader::new(pem.as_bytes())) {
                roots.add(cert.ok()?).ok()?;
            }
            if roots.is_empty() {
                return None;
            }
        }
        None => roots.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned()),
    }
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let config = ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .ok()?
        .with_root_certificates(roots)
        .with_no_client_auth();
    Some(config)
}
