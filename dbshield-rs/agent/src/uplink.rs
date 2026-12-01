//! Modo "agente en la nube del cliente": el agente corre en la red del usuario y habla con
//! db-shield.lat solo hacia afuera, con el enlace común de `dbshield-uplink`:
//! rutas asignadas (cada 10 s), eventos (cada 2 s) y latido (cada 10 s).
//!
//! Variables: `DBSHIELD_CONTROL_URL` (https://...), `DBSHIELD_AGENT_KEY`,
//! `DBSHIELD_CONTROL_CA_FILE` (CA propia, opcional) y `DBSHIELD_CONTROL_ALLOW_HTTP=1`
//! (solo para pruebas locales).

use crate::Shared;
pub use dbshield_uplink::Uplink;
use serde_json::json;
use std::fs;
use std::path::Path;
use std::sync::Arc;
use std::time::{Duration, Instant};

/// Bucle del enlace (hilo propio: las llamadas HTTP son bloqueantes).
pub fn run(uplink: Uplink, shared: Arc<Shared>) {
    let dir = shared.events.dir().to_path_buf();
    let mut last_config = Instant::now() - Duration::from_secs(60);
    let mut last_heartbeat = Instant::now() - Duration::from_secs(60);
    let mut failing = false;
    loop {
        let mut errors = Vec::new();
        if last_config.elapsed() >= Duration::from_secs(10) {
            last_config = Instant::now();
            if let Err(e) = sync_routes(&uplink, &dir) {
                errors.push(format!("rutas: {e}"));
            }
        }
        match uplink.upload_events(&dir, None) {
            Ok(result) if result.rejected > 0 => {
                eprintln!("DB-Shield: el backend rechazó {} eventos (conexión no asignada a este agente).", result.rejected)
            }
            Ok(_) => {}
            Err(e) => errors.push(format!("eventos: {e}")),
        }
        if last_heartbeat.elapsed() >= Duration::from_secs(10) {
            last_heartbeat = Instant::now();
            let routes = shared.route_status.lock().unwrap_or_else(|e| e.into_inner()).clone();
            let cache = shared.metrics.cache.stats();
            let body = json!({
                "version": env!("CARGO_PKG_VERSION"),
                "kind": "agent",
                "routes": routes,
                "pendingEvents": dbshield_uplink::pending(&dir).len(),
                "cache": { "hits": cache.hits, "misses": cache.misses },
            });
            if let Err(e) = uplink.heartbeat(&body) {
                errors.push(format!("latido: {e}"));
            }
        }
        // Un aviso por cambio de estado, no uno cada 2 s.
        match (errors.is_empty(), failing) {
            (false, false) => eprintln!("DB-Shield: sin enlace con el backend ({}); los eventos se guardan en disco.", errors.join("; ")),
            (true, true) => println!("DB-Shield: enlace con el backend restablecido."),
            _ => {}
        }
        failing = !errors.is_empty();
        std::thread::sleep(Duration::from_secs(2));
    }
}

/// Escribe `routes.json` con lo que asignó el backend; `routes::reconcile` hace el resto.
fn sync_routes(uplink: &Uplink, dir: &Path) -> Result<(), String> {
    let config = uplink.config()?;
    let routes = config.get("routes").filter(|r| r.is_array()).ok_or("respuesta sin rutas")?;
    let bytes = serde_json::to_vec(routes).map_err(|e| e.to_string())?;
    let file = dir.join("routes.json");
    if fs::read(&file).ok().as_deref() == Some(bytes.as_slice()) {
        return Ok(());
    }
    let temp = dir.join("routes.tmp");
    fs::write(&temp, bytes).and_then(|_| fs::rename(&temp, &file)).map_err(|e| e.to_string())
}
