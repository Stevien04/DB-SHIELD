//! Eventos de la extensión, con el mismo formato que el agente y el proxy Python, para que
//! el backend los importe igual (`pending-history/<uuid>.json`, alerta inmediata por
//! WatchService). Se escriben con el sistema de archivos, fuera de la transacción: un
//! ROLLBACK por la consulta bloqueada no borra el evento. Nunca se guarda el SQL.

use dbshield_core::{AppContext, Rule};
use pgrx::pg_sys;
use serde_json::json;
use std::ffi::CStr;
use std::fs::{self, OpenOptions};
use std::io::{self, Write};
#[cfg(unix)]
use std::os::unix::fs::PermissionsExt;
use std::path::Path;
use std::time::SystemTime;

/// Monitoreo de salida de una sentencia ya ejecutada.
pub struct Activity {
    pub operation: &'static str,
    pub tables: Vec<String>,
    pub rows: u64,
    pub duration_ms: f64,
}

pub fn write(dir: &str, rule: Option<Rule>, context: &AppContext, detect_only: bool, activity: Option<&Activity>) -> io::Result<()> {
    let decision = if rule.is_some() && !detect_only { "blocked" } else { "allowed" };
    emit(dir, rule.map(Rule::code), decision, context, activity)
}

/// Actividad (ya ejecutada, por eso siempre "allowed"). `alert` = `LECTURA_MASIVA` si aplica.
pub fn write_activity(dir: &str, alert: Option<&str>, context: &AppContext, activity: &Activity) -> io::Result<()> {
    emit(dir, alert, "allowed", context, Some(activity))
}

fn emit(dir: &str, rule: Option<&str>, decision: &str, context: &AppContext, activity: Option<&Activity>) -> io::Result<()> {
    let queue = Path::new(dir).join("pending-history");
    fs::create_dir_all(&queue)?;
    // Si db-shield.lat lleva mucho sin responder, no se llena el disco del servidor: el
    // bloqueo ocurre igual y queda en el log de PostgreSQL.
    let pending = fs::read_dir(&queue)?.take(dbshield_uplink::MAX_PENDING).count();
    if pending >= dbshield_uplink::MAX_PENDING {
        return Err(io::Error::other("cola de eventos llena (DB-Shield no responde)"));
    }
    let id = uuid::Uuid::new_v4().to_string();
    let mut event = json!({
        "id": id,
        "database": database_name(),
        "username": session_user(),
        "origin": client_address(),
        "rule": rule.unwrap_or(""),
        "decision": decision,
        "timestamp": humantime::format_rfc3339_micros(SystemTime::now()).to_string(),
        "engine": "postgresql",
        "agent": "pg-extension",
    });
    if let Some(user) = &context.app_user {
        event["appUser"] = json!(user);
    }
    if let Some(ip) = &context.client_ip {
        event["clientIp"] = json!(ip);
    }
    if let Some(route) = &context.route {
        event["appRoute"] = json!(route);
    }
    if let Some(activity) = activity {
        event["operation"] = json!(activity.operation);
        event["tables"] = json!(activity.tables);
        event["rows"] = json!(activity.rows);
        event["durationMs"] = json!((activity.duration_ms * 1000.0).round() / 1000.0);
    }
    let line = serde_json::to_string(&event)?;
    let temp = queue.join(format!("{id}.tmp"));
    {
        let mut file = fs::File::create(&temp)?;
        file.write_all(line.as_bytes())?;
        file.sync_all()?;
    }
    fs::rename(&temp, queue.join(format!("{id}.json")))?;
    if rule.is_some() {
        // El agente rota este archivo; aquí solo se agrega la línea. Lo comparten el agente
        // y la extensión (grupo común): se deja escribible por el grupo.
        let path = Path::new(dir).join("blocked.jsonl");
        let mut log = OpenOptions::new().create(true).append(true).open(&path)?;
        // En Windows los permisos los hereda de la carpeta (ACL del servicio de PostgreSQL).
        #[cfg(unix)]
        let _ = fs::set_permissions(&path, fs::Permissions::from_mode(0o660));
        writeln!(log, "{line}")?;
    }
    Ok(())
}

pub fn session_user() -> String {
    unsafe { owned(pg_sys::GetUserNameFromId(pg_sys::GetSessionUserId(), true)) }
}

fn database_name() -> String {
    unsafe { owned(pg_sys::get_database_name(pg_sys::MyDatabaseId)) }
}

/// IP del cliente (`inet_client_addr()`); `local` si llega por socket Unix.
fn client_address() -> String {
    unsafe {
        match pgrx::direct_function_call_as_datum(pg_sys::inet_client_addr, &[]) {
            None => "local".to_string(),
            Some(inet) => match pgrx::direct_function_call_as_datum(pg_sys::inet_out, &[Some(inet)]) {
                Some(text) => {
                    let value = owned(text.cast_mut_ptr::<std::ffi::c_char>());
                    // inet_out añade la máscara solo si no es /32 o /128.
                    value.split('/').next().unwrap_or("").to_string()
                }
                None => "unknown".to_string(),
            },
        }
    }
}

unsafe fn owned(ptr: *const std::ffi::c_char) -> String {
    if ptr.is_null() {
        String::new()
    } else {
        CStr::from_ptr(ptr).to_string_lossy().into_owned()
    }
}
