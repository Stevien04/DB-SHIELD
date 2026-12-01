//! Agente DB-Shield 2.0 (Rust). Reemplaza al proxy Python `sql-proxy/proxy.py` con el
//! mismo comportamiento, los mismos archivos de eventos y las mismas métricas, y usa
//! `dbshield-core` para decidir.
//!
//! Variables de entorno (mismas que el proxy Python):
//! - `UPSTREAM_HOST` / `UPSTREAM_PORT`: PostgreSQL interno (por defecto `internal-db:5432`).
//! - `LISTEN_PORT`: puerto del agente (5432).
//! - `METRICS_PORT`: métricas Prometheus (9102).
//! - `EVENTS_DIR`: carpeta compartida con el backend (`/events`).
//! - `MYSQL_UPSTREAM_HOST` / `MYSQL_UPSTREAM_PORT`: MySQL o MariaDB propio (opcional; sin
//!   esta variable no se abre el puerto MySQL). `MYSQL_LISTEN_PORT`: puerto del agente (3306).
//! - `DECISION_CACHE_SIZE`: decisiones que se recuerdan (10000; 0 la desactiva).
//! - `PROVIDER_LOGS_PORT`: entrada interna de logs del proveedor (9103; 0 la desactiva).
//!   `AGENT_EGRESS_IPS`: IPs públicas de DB-Shield, para detectar conexiones directas.
//!
//! - `DBSHIELD_CONTROL_URL` / `DBSHIELD_AGENT_KEY`: agente en la nube del cliente (ver
//!   `uplink.rs`). Con `UPSTREAM_HOST` vacío no se abre el puerto PostgreSQL por defecto:
//!   solo las rutas que asigna el backend.
//!
//! `dbshield-agent --scan-log ARCHIVO [postgresql|mysql|mariadb] [formato]` revisa un log
//! guardado e imprime los hallazgos (sin SQL), sin escribir eventos.

mod events;
mod log_ingest;
mod metrics;
mod mysql;
mod protocol;
mod provider_logs;
mod routes;
mod session;
mod uplink;

use events::EventLog;
use metrics::Metrics;
use serde_json::Value;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::net::TcpListener;

pub struct Shared {
    pub upstream_host: String,
    pub upstream_port: u16,
    pub listen_port: u16,
    /// MySQL/MariaDB propio detrás del agente (opcional).
    pub mysql_upstream: Option<(String, u16)>,
    pub metrics: Arc<Metrics>,
    pub events: Arc<EventLog>,
    pub route_status: Mutex<Value>,
}

fn env_or(name: &str, default: &str) -> String {
    std::env::var(name).unwrap_or_else(|_| default.to_string())
}

fn port(name: &str, default: u16) -> u16 {
    std::env::var(name).ok().and_then(|v| v.parse().ok()).unwrap_or(default)
}

/// `dbshield-agent --health`: chequeo de Docker. Sano si el latido tiene menos de 30 s.
fn health() -> std::process::ExitCode {
    let path = std::path::Path::new(&env_or("EVENTS_DIR", "/events")).join("status.json");
    let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap_or_default().as_secs_f64();
    let fresh = std::fs::read_to_string(path)
        .ok()
        .and_then(|text| serde_json::from_str::<Value>(&text).ok())
        .and_then(|status| status["timestamp"].as_f64())
        .is_some_and(|timestamp| now - timestamp < 30.0);
    if fresh { std::process::ExitCode::SUCCESS } else { std::process::ExitCode::FAILURE }
}

fn main() -> std::process::ExitCode {
    if std::env::args().nth(1).as_deref() == Some("--health") {
        return health();
    }
    if std::env::args().nth(1).as_deref() == Some("--scan-log") {
        return scan_log();
    }
    let runtime = tokio::runtime::Builder::new_multi_thread().enable_all().build().expect("runtime");
    match runtime.block_on(run()) {
        Ok(()) => std::process::ExitCode::SUCCESS,
        Err(error) => {
            eprintln!("DB-Shield agente detenido: {error}");
            std::process::ExitCode::FAILURE
        }
    }
}

async fn run() -> std::io::Result<()> {
    let shared = Arc::new(Shared {
        upstream_host: env_or("UPSTREAM_HOST", "internal-db"),
        upstream_port: port("UPSTREAM_PORT", 5432),
        listen_port: port("LISTEN_PORT", 5432),
        mysql_upstream: std::env::var("MYSQL_UPSTREAM_HOST")
            .ok()
            .filter(|h| !h.is_empty())
            .map(|h| (h, port("MYSQL_UPSTREAM_PORT", 3306))),
        metrics: Arc::new(Metrics::new(Arc::new(dbshield_core::DecisionCache::new(
            std::env::var("DECISION_CACHE_SIZE").ok().and_then(|v| v.parse().ok()).unwrap_or(10_000),
        )))),
        events: Arc::new(EventLog::new(env_or("EVENTS_DIR", "/events").into())),
        route_status: Mutex::new(Value::Object(Default::default())),
    });
    std::fs::create_dir_all(shared.events.dir())?;

    // Agente en la nube del cliente: rutas y eventos por HTTPS saliente.
    match uplink::Uplink::from_env() {
        Ok(Some(link)) => {
            let shared = shared.clone();
            std::thread::spawn(move || uplink::run(link, shared));
            println!("DB-Shield: modo agente del cliente; enlace saliente con el backend activo.");
        }
        Ok(None) => {}
        Err(message) => return Err(std::io::Error::other(message)),
    }
    let listener = if shared.upstream_host.is_empty() {
        None
    } else {
        Some(TcpListener::bind(("0.0.0.0", shared.listen_port)).await?)
    };
    let metrics_listener = TcpListener::bind(("0.0.0.0", port("METRICS_PORT", 9102))).await?;
    tokio::spawn(metrics::serve(metrics_listener, shared.metrics.clone()));
    tokio::spawn(routes::reconcile(shared.clone()));
    tokio::spawn(heartbeat(shared.clone()));
    let logs_port = port("PROVIDER_LOGS_PORT", 9103);
    if logs_port != 0 {
        let token = log_ingest::token(shared.events.dir())?;
        let logs_listener = TcpListener::bind(("0.0.0.0", logs_port)).await?;
        tokio::spawn(log_ingest::serve(logs_listener, shared.clone(), token));
    }
    if let Some((host, upstream_port)) = shared.mysql_upstream.clone() {
        let mysql_listener = TcpListener::bind(("0.0.0.0", port("MYSQL_LISTEN_PORT", 3306))).await?;
        println!("DB-Shield: MySQL/MariaDB protegido en :{} → {host}:{upstream_port}", mysql_listener.local_addr()?.port());
        let shared = shared.clone();
        tokio::spawn(async move {
            loop {
                if let Ok((stream, _)) = mysql_listener.accept().await {
                    tokio::spawn(mysql::serve(stream, None, shared.clone()));
                }
            }
        });
    }

    println!(
        "DB-Shield agente Rust {} iniciado en :{}; política activa (dbshield-core, 10 reglas).",
        env!("CARGO_PKG_VERSION"),
        shared.listen_port
    );
    let Some(listener) = listener else {
        // Solo rutas: el proceso sigue vivo con sus tareas.
        std::future::pending::<()>().await;
        return Ok(());
    };
    loop {
        let (stream, _) = match listener.accept().await {
            Ok(accepted) => accepted,
            Err(_) => continue,
        };
        tokio::spawn(session::serve(stream, None, shared.clone()));
    }
}

fn scan_log() -> std::process::ExitCode {
    let args: Vec<String> = std::env::args().collect();
    let Some(path) = args.get(2) else {
        eprintln!("Uso: dbshield-agent --scan-log ARCHIVO [postgresql|mysql|mariadb] [postgres|mysql-general|mysql-audit]");
        return std::process::ExitCode::from(2);
    };
    let engine = match args.get(3).map(String::as_str).unwrap_or("postgresql") {
        "mysql" => dbshield_core::Engine::MySql,
        "mariadb" => dbshield_core::Engine::MariaDb,
        _ => dbshield_core::Engine::Postgres,
    };
    let default_format = if engine == dbshield_core::Engine::Postgres { "postgres" } else { "mysql-general" };
    let Some(format) = provider_logs::Format::parse(args.get(4).map(String::as_str).unwrap_or(default_format)) else {
        eprintln!("Formato desconocido");
        return std::process::ExitCode::from(2);
    };
    let text = match std::fs::read(path) {
        Ok(bytes) => String::from_utf8_lossy(&bytes).into_owned(),
        Err(error) => {
            eprintln!("No se pudo leer {path}: {error}");
            return std::process::ExitCode::from(2);
        }
    };
    let cache = dbshield_core::DecisionCache::new(10_000);
    let result = provider_logs::scan(&text, format, engine, &provider_logs::ScanConfig::from_env(), &cache);
    let findings: Vec<Value> = result
        .findings
        .iter()
        .map(|f| serde_json::json!({"rule": f.rule, "user": f.user, "database": f.database, "origin": f.origin}))
        .collect();
    println!(
        "{}",
        serde_json::json!({"lines": result.lines, "statements": result.statements, "repeated": result.repeated, "findings": findings})
    );
    if result.findings.is_empty() { std::process::ExitCode::SUCCESS } else { std::process::ExitCode::from(1) }
}

async fn heartbeat(shared: Arc<Shared>) {
    loop {
        let routes = shared.route_status.lock().unwrap_or_else(|e| e.into_inner()).clone();
        let upstream = shared.upstream_host.clone();
        let log = shared.events.clone();
        let listen = shared.listen_port;
        let _ = tokio::task::spawn_blocking(move || log.heartbeat(&upstream, listen, routes)).await;
        tokio::time::sleep(Duration::from_secs(10)).await;
    }
}
