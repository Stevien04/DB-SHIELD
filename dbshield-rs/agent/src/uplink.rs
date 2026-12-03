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
    // Base local detrás del agente (sin ruta del panel): sus eventos no traen conexión y el
    // panel los rechazaría. Si la clave es de una sola base, se marcan con ella.
    let mut connection: Option<i64> = None;
    loop {
        let mut errors = Vec::new();
        if last_config.elapsed() >= Duration::from_secs(10) {
            last_config = Instant::now();
            match sync_routes(&uplink, &dir) {
                Ok(only) => connection = only,
                Err(e) => errors.push(format!("rutas: {e}")),
            }
        }
        match uplink.upload_events(&dir, connection) {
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
/// Devuelve la conexión de la clave cuando es una sola.
fn sync_routes(uplink: &Uplink, dir: &Path) -> Result<Option<i64>, String> {
    let config = uplink.config()?;
    let only = only_connection(&config);
    let routes = config.get("routes").filter(|r| r.is_array()).ok_or("respuesta sin rutas")?;
    let bytes = serde_json::to_vec(routes).map_err(|e| e.to_string())?;
    let file = dir.join("routes.json");
    if fs::read(&file).ok().as_deref() == Some(bytes.as_slice()) {
        return Ok(only);
    }
    let temp = dir.join("routes.tmp");
    fs::write(&temp, bytes).and_then(|_| fs::rename(&temp, &file)).map_err(|e| e.to_string())?;
    Ok(only)
}

/// Con varias bases no se adivina a cuál pertenece un evento.
fn only_connection(config: &serde_json::Value) -> Option<i64> {
    match dbshield_uplink::connection_ids(config).as_slice() {
        [id] => Some(*id),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn marks_events_only_when_the_key_has_one_database() {
        assert_eq!(only_connection(&json!({"connections": [{"id": 7}], "routes": []})), Some(7));
        assert_eq!(only_connection(&json!({"connections": [{"id": 7}, {"id": 8}], "routes": []})), None);
        assert_eq!(only_connection(&json!({"connections": [], "routes": []})), None);
    }
}
