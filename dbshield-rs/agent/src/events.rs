//! Registro de decisiones. Mismo formato que el proxy Python: un archivo JSON por
//! decisión en `pending-history/` (el backend lo importa en cuanto aparece) y una
//! línea en `blocked.jsonl` por cada bloqueo. Nunca se guarda SQL, parámetros,
//! tokens ni contraseñas.

use dbshield_core::{AppContext, Rule};
use serde_json::{json, Value};
use std::fs::{self, OpenOptions};
use std::io::{self, Write};
use std::os::unix::fs::PermissionsExt;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

const MAX_PENDING: usize = 10_000;
const MAX_BLOCKED_LOG: u64 = 5 * 1024 * 1024;

pub struct EventLog {
    dir: PathBuf,
    blocked_lock: Mutex<()>,
}

pub struct Decision<'a> {
    pub engine: &'a str,
    pub database: &'a str,
    pub username: &'a str,
    pub origin: &'a str,
    pub rule: Option<Rule>,
    pub connection_id: Option<i64>,
    pub context: &'a AppContext,
}

impl EventLog {
    pub fn new(dir: PathBuf) -> Self {
        EventLog { dir, blocked_lock: Mutex::new(()) }
    }

    pub fn dir(&self) -> &Path {
        &self.dir
    }

    /// Persiste la decisión antes de reenviar la consulta. Si falla, el agente
    /// corta la conexión sin reenviar nada (falla cerrado).
    pub fn record(&self, decision: &Decision) -> io::Result<()> {
        let mut event = json!({
            "database": decision.database,
            "username": decision.username,
            "origin": decision.origin,
            "rule": decision.rule.map(Rule::code).unwrap_or(""),
            "decision": if decision.rule.is_some() { "blocked" } else { "allowed" },
            "engine": decision.engine,
        });
        if let Some(connection) = decision.connection_id {
            event["connectionId"] = json!(connection);
        }
        add_context(&mut event, decision.context);
        let line = self.enqueue(event)?;

        if decision.rule.is_some() {
            let _guard = self.blocked_lock.lock().unwrap_or_else(|e| e.into_inner());
            let path = self.dir.join("blocked.jsonl");
            if fs::metadata(&path).map(|m| m.len() > MAX_BLOCKED_LOG).unwrap_or(false) {
                fs::rename(&path, self.dir.join("blocked.previous.jsonl"))?;
            }
            let mut file = OpenOptions::new().create(true).append(true).open(&path)?;
            // Compartido con la extensión dbshield de PostgreSQL (mismo grupo): escribible por el grupo.
            let _ = fs::set_permissions(&path, fs::Permissions::from_mode(0o660));
            writeln!(file, "{line}")?;
        }
        Ok(())
    }

    /// Hallazgo en los logs del proveedor: la consulta ya se ejecutó (no es un bloqueo),
    /// así que va como `allowed` con regla y `source: provider-log`.
    pub fn record_provider_finding(&self, engine: &str, connection_id: Option<i64>, finding: &crate::provider_logs::Finding) -> io::Result<()> {
        let mut event = json!({
            "database": finding.database,
            "username": finding.user,
            "origin": finding.origin,
            "rule": finding.rule,
            "decision": "allowed",
            "engine": engine,
            "source": "provider-log",
        });
        if let Some(connection) = connection_id {
            event["connectionId"] = json!(connection);
        }
        self.enqueue(event).map(|_| ())
    }

    /// Escribe el evento en `pending-history/` (archivo temporal + rename) y devuelve la línea.
    fn enqueue(&self, mut event: Value) -> io::Result<String> {
        let queue = self.dir.join("pending-history");
        fs::create_dir_all(&queue)?;
        let pending = fs::read_dir(&queue)?
            .filter_map(Result::ok)
            .filter(|e| e.path().extension().is_some_and(|x| x == "json"))
            .take(MAX_PENDING)
            .count();
        if pending >= MAX_PENDING {
            return Err(io::Error::other("Cola de historial llena; se detiene la consulta antes de reenviarla"));
        }
        let id = uuid::Uuid::new_v4().to_string();
        event["id"] = json!(id);
        event["timestamp"] = json!(humantime::format_rfc3339_micros(SystemTime::now()).to_string());
        event["agent"] = json!("rust");
        let line = serde_json::to_string(&event)?;
        let temp = queue.join(format!("{id}.tmp"));
        {
            let mut file = fs::File::create(&temp)?;
            file.write_all(line.as_bytes())?;
            file.sync_all()?;
        }
        fs::rename(&temp, queue.join(format!("{id}.json")))?;
        Ok(line)
    }

    /// Latido que vigila el backend (`status.json`, alerta si pasa de 120 s).
    pub fn heartbeat(&self, upstream: &str, port: u16, routes: Value) -> io::Result<()> {
        let now = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_secs_f64();
        let status = json!({
            "timestamp": now,
            "upstream": upstream,
            "port": port,
            "routes": routes,
            "agent": "rust",
            "version": env!("CARGO_PKG_VERSION"),
        });
        let temp = self.dir.join("status.tmp");
        fs::write(&temp, serde_json::to_vec(&status)?)?;
        fs::rename(temp, self.dir.join("status.json"))
    }
}

fn add_context(event: &mut Value, context: &AppContext) {
    if let Some(user) = &context.app_user {
        event["appUser"] = json!(user);
    }
    if let Some(ip) = &context.client_ip {
        event["clientIp"] = json!(ip);
    }
    if let Some(route) = &context.route {
        event["appRoute"] = json!(route);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn records_blocked_event_without_sql() {
        let dir = std::env::temp_dir().join(format!("dbshield-test-{}", uuid::Uuid::new_v4()));
        let log = EventLog::new(dir.clone());
        let context = AppContext { app_user: Some("maria@empresa.com".into()), client_ip: Some("190.45.1.2".into()), route: None };
        log.record(&Decision {
            engine: "postgresql",
            database: "ventas",
            username: "app",
            origin: "10.0.0.5",
            rule: Some(Rule::TautologiaOr),
            connection_id: Some(7),
            context: &context,
        })
        .unwrap();
        let files: Vec<_> = fs::read_dir(dir.join("pending-history")).unwrap().collect();
        assert_eq!(files.len(), 1);
        let text = fs::read_to_string(files[0].as_ref().unwrap().path()).unwrap();
        let event: Value = serde_json::from_str(&text).unwrap();
        assert_eq!(event["decision"], "blocked");
        assert_eq!(event["rule"], "TAUTOLOGIA_OR");
        assert_eq!(event["connectionId"], 7);
        assert_eq!(event["appUser"], "maria@empresa.com");
        assert_eq!(event["clientIp"], "190.45.1.2");
        assert!(event["timestamp"].as_str().unwrap().ends_with('Z'));
        assert!(fs::read_to_string(dir.join("blocked.jsonl")).unwrap().contains("TAUTOLOGIA_OR"));
        fs::remove_dir_all(dir).unwrap();
    }
}
