//! Proceso de fondo de la extensión: avisa a db-shield.lat. La protección (revisar y
//! bloquear) ocurre en cada sesión, dentro del motor; este proceso solo **envía** los
//! eventos que esas sesiones dejaron en disco, con el enlace común `dbshield-uplink`.
//!
//! ```text
//! shared_preload_libraries = 'dbshield'
//! dbshield.control_url     = 'https://db-shield.lat'
//! dbshield.agent_key       = 'dba_...'     # clave de esta base (panel → Protección)
//! ```
//!
//! Sin `control_url` no se envía nada (la extensión sigue protegiendo igual). Si
//! db-shield.lat no responde, los eventos se acumulan en disco y salen al volver.
//! Se reconfigura con `SELECT pg_reload_conf()`.

use dbshield_uplink::{connection_ids, pending, Backoff, Uplink};
use pgrx::bgworkers::{BackgroundWorker, BackgroundWorkerBuilder, SignalWakeFlags};
use pgrx::prelude::*;
use serde_json::json;
use std::path::Path;
use std::time::{Duration, Instant, SystemTime};

pub const STATUS_FILE: &str = "uplink-status.json";

pub fn register() {
    BackgroundWorkerBuilder::new("dbshield uplink")
        .set_type("dbshield uplink")
        .set_function("dbshield_uplink_main")
        .set_library("dbshield")
        .set_restart_time(Some(Duration::from_secs(10)))
        .load();
}

#[pg_guard]
#[no_mangle]
pub extern "C-unwind" fn dbshield_uplink_main(_arg: pg_sys::Datum) {
    BackgroundWorker::attach_signal_handlers(SignalWakeFlags::SIGHUP | SignalWakeFlags::SIGTERM);
    let mut link: Option<(String, Uplink)> = None;
    let mut connection: Option<i64> = None;
    let mut last_config = Instant::now() - Duration::from_secs(60);
    let mut last_heartbeat = Instant::now() - Duration::from_secs(60);
    let mut last_error: Option<String> = None;
    let mut last_ok: Option<SystemTime> = None;
    let mut backoff = Backoff::new();

    while BackgroundWorker::wait_latch(Some(Duration::from_secs(2))) {
        if BackgroundWorker::sighup_received() {
            unsafe { pg_sys::ProcessConfigFile(pg_sys::GucContext::PGC_SIGHUP) };
        }
        let settings = crate::uplink_settings();
        let Some((url, key, ca)) = settings else {
            link = None;
            continue;
        };
        let Some(dir) = crate::events_dir() else { continue };
        let signature = format!("{url}|{key}|{}", ca.as_deref().unwrap_or(""));
        if link.as_ref().map(|(s, _)| s) != Some(&signature) {
            match Uplink::new(&url, &key, ca.as_deref(), false) {
                Ok(uplink) => {
                    link = Some((signature, uplink));
                    connection = None;
                    last_config = Instant::now() - Duration::from_secs(60);
                    backoff.success(); // configuración nueva (p. ej. otra clave): se prueba ya
                }
                Err(error) => {
                    report(&mut last_error, Some(format!("configuración: {error}")));
                    link = None;
                    continue;
                }
            }
        }
        // Si el panel falló o rechazó la clave, se espera cada vez más (hasta ~5 min) en lugar
        // de insistir cada 2 s; los eventos siguen en disco.
        if !backoff.ready() {
            continue;
        }
        let uplink = &link.as_ref().unwrap().1;
        let mut errors = Vec::new();

        if connection.is_none() || last_config.elapsed() >= Duration::from_secs(60) {
            last_config = Instant::now();
            match uplink.config() {
                Ok(config) => match connection_ids(&config).first() {
                    Some(id) => connection = Some(*id),
                    None => errors.push("esta clave no tiene una base asignada en DB-Shield".to_string()),
                },
                Err(e) => errors.push(format!("configuración: {e}")),
            }
        }
        // Tras un fallo no se hacen más llamadas en esta vuelta.
        if errors.is_empty() && connection.is_some() {
            if let Err(e) = uplink.upload_events(Path::new(&dir), connection) {
                errors.push(format!("eventos: {e}"));
            }
        }
        if errors.is_empty() && last_heartbeat.elapsed() >= Duration::from_secs(10) {
            last_heartbeat = Instant::now();
            let body = json!({
                "version": env!("CARGO_PKG_VERSION"),
                "kind": "pg-extension",
                "engine": "postgresql",
                "serverVersion": server_version(),
                "mode": crate::mode_name(),
                "enabled": crate::enabled(),
                "pendingEvents": pending(Path::new(&dir)).len(),
            });
            if let Err(e) = uplink.heartbeat(&body) {
                errors.push(format!("latido: {e}"));
            }
        }
        if errors.is_empty() {
            last_ok = Some(SystemTime::now());
            backoff.success();
        } else {
            let wait = backoff.failure();
            if backoff.failures() % 10 == 0 {
                pgrx::log!("dbshield: {} intentos sin enlace con DB-Shield; el próximo en {} s", backoff.failures(), wait.as_secs());
            }
        }
        report(&mut last_error, (!errors.is_empty()).then(|| errors.join("; ")));
        write_status(&dir, last_ok, last_error.as_deref(), connection);
    }
}

/// Un mensaje en el log del servidor por cambio de estado, no uno cada 2 s.
fn report(last: &mut Option<String>, now: Option<String>) {
    if *last != now {
        match &now {
            Some(error) => pgrx::log!("dbshield: sin enlace con DB-Shield ({error}); los eventos se guardan en disco"),
            None => pgrx::log!("dbshield: enlace con DB-Shield activo"),
        }
        *last = now;
    }
}

/// Estado para `dbshield.status()` (las sesiones no ven la memoria de este proceso).
fn write_status(dir: &str, last_ok: Option<SystemTime>, error: Option<&str>, connection: Option<i64>) {
    let status = json!({
        "lastOk": last_ok.map(|t| humantime::format_rfc3339_seconds(t).to_string()),
        "error": error,
        "connectionId": connection,
    });
    let temp = Path::new(dir).join(format!("{STATUS_FILE}.tmp"));
    if std::fs::write(&temp, status.to_string()).is_ok() {
        let _ = std::fs::rename(temp, Path::new(dir).join(STATUS_FILE));
    }
}

/// "PostgreSQL 16.16". Se usa `PG_VERSION` y no `PG_VERSION_STR`: en Windows esta última se
/// arma con `_MSC_VER` en `pg_config.h` y pgrx no la genera.
fn server_version() -> String {
    format!("PostgreSQL {}", pg_sys::PG_VERSION.to_string_lossy())
}
