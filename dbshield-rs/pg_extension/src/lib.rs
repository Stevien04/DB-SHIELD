//! # Extensión `dbshield` para PostgreSQL (DB-Shield 2.0, caso A: base en un VPS propio)
//!
//! La base se protege a sí misma: **cualquier** cliente (aplicación, pgAdmin, HeidiSQL,
//! psql) pasa por la extensión, incluso si se conecta directo al puerto 5432.
//!
//! - Se engancha en `post_parse_analyze_hook`: revisa cada sentencia del cliente
//!   **antes de que se ejecute** con las mismas 10 reglas de `dbshield-core`.
//! - Si la consulta incumple una regla, la rechaza con SQLSTATE 42501.
//! - El evento se escribe **fuera de la transacción** (un archivo en `dbshield.events_dir`),
//!   así que no se pierde cuando la transacción se aborta. Es la corrección al diseño
//!   original con `NOTIFY`, que se deshace junto con la transacción bloqueada.
//!
//! Se carga con `shared_preload_libraries = 'dbshield'`. `CREATE EXTENSION dbshield` solo
//! añade funciones de ayuda (`dbshield.inspect`, `dbshield.status`).

mod events;
mod facts;
mod monitor;
mod suspicious;
mod uplink;

use dbshield_core::{context_from_comment, inspect_facts, AppContext, Engine, Inspection, Rule, MAX_SQL_BYTES};
use pgrx::prelude::*;
use pgrx::{GucContext, GucFlags, GucRegistry, GucSetting};
use std::cell::RefCell;
use std::ffi::{CStr, CString};

pgrx::pg_module_magic!();

// ---------- Configuración (postgresql.conf o `-c` al arrancar) ----------

/// Activa o desactiva la protección (solo superusuario).
static ENABLED: GucSetting<bool> = GucSetting::<bool>::new(true);
/// `block` (rechaza) o `detect` (solo registra y avisa).
static MODE: GucSetting<Option<CString>> = GucSetting::<Option<CString>>::new(Some(c"block"));
/// Los superusuarios quedan fuera por defecto: migraciones, pg_dump, el DBA. Las aplicaciones
/// deben conectarse con usuarios sin superusuario (un superusuario podría desactivar la extensión).
static EXEMPT_SUPERUSERS: GucSetting<bool> = GucSetting::<bool>::new(true);
/// Roles exentos, separados por comas.
static EXEMPT_ROLES: GucSetting<Option<CString>> = GucSetting::<Option<CString>>::new(None);
/// Carpeta compartida con el backend de DB-Shield (los eventos van a `pending-history/`).
static EVENTS_DIR: GucSetting<Option<CString>> = GucSetting::<Option<CString>>::new(None);
/// Registrar también las consultas permitidas (desactivado: un archivo por consulta es caro).
static LOG_ALLOWED: GucSetting<bool> = GucSetting::<bool>::new(false);
/// Contexto que declara la aplicación del cliente (cualquier usuario puede fijarlo en su sesión).
static APP_USER: GucSetting<Option<CString>> = GucSetting::<Option<CString>>::new(None);
static CLIENT_IP: GucSetting<Option<CString>> = GucSetting::<Option<CString>>::new(None);
/// Monitoreo de salida: registrar cada sentencia ejecutada con filas, tiempo y tablas.
static LOG_ACTIVITY: GucSetting<bool> = GucSetting::<bool>::new(false);
/// Alerta de lectura masiva: un SELECT que devuelve al menos estas filas (0 = desactivado).
static LARGE_READ_ROWS: GucSetting<i32> = GucSetting::<i32>::new(1000);
/// Interno: lo activa `dbshield.quarantine_restore` para reescribir una fila retenida.
/// Es SUSET, así que un usuario de aplicación no puede usarlo para saltarse la cuarentena.
static RESTORING: GucSetting<bool> = GucSetting::<bool>::new(false);
/// Enlace con db-shield.lat (el proceso de fondo envía ahí los eventos).
static CONTROL_URL: GucSetting<Option<CString>> = GucSetting::<Option<CString>>::new(None);
/// Clave de esta base (panel de DB-Shield → Protección). Solo la ve un superusuario.
static AGENT_KEY: GucSetting<Option<CString>> = GucSetting::<Option<CString>>::new(None);
/// CA propia de DB-Shield (opcional; por defecto, las CA públicas).
static CONTROL_CA_FILE: GucSetting<Option<CString>> = GucSetting::<Option<CString>>::new(None);

static mut PREVIOUS_HOOK: pg_sys::post_parse_analyze_hook_type = None;

thread_local! {
    /// Una cadena con varias sentencias se revisa entera una sola vez (como el proxy):
    /// si cualquiera es peligrosa, no se ejecuta ninguna.
    static LAST: RefCell<Option<(usize, u64, Inspection)>> = const { RefCell::new(None) };
}

#[pg_guard]
pub extern "C-unwind" fn _PG_init() {
    GucRegistry::define_bool_guc(c"dbshield.enabled", c"Activa la protección de DB-Shield.", c"", &ENABLED, GucContext::Suset, GucFlags::default());
    GucRegistry::define_string_guc(c"dbshield.mode", c"block (rechaza) o detect (solo registra).", c"", &MODE, GucContext::Suset, GucFlags::default());
    GucRegistry::define_bool_guc(c"dbshield.exempt_superusers", c"No inspeccionar a superusuarios.", c"", &EXEMPT_SUPERUSERS, GucContext::Suset, GucFlags::default());
    GucRegistry::define_string_guc(c"dbshield.exempt_roles", c"Roles exentos, separados por comas.", c"", &EXEMPT_ROLES, GucContext::Suset, GucFlags::default());
    GucRegistry::define_string_guc(c"dbshield.events_dir", c"Carpeta de eventos compartida con el backend de DB-Shield.", c"", &EVENTS_DIR, GucContext::Sighup, GucFlags::default());
    GucRegistry::define_bool_guc(c"dbshield.log_allowed", c"Registrar también las consultas permitidas.", c"", &LOG_ALLOWED, GucContext::Suset, GucFlags::default());
    GucRegistry::define_string_guc(c"dbshield.usuario_app", c"Usuario final declarado por la aplicación.", c"", &APP_USER, GucContext::Userset, GucFlags::default());
    GucRegistry::define_string_guc(c"dbshield.ip_cliente", c"IP real del visitante declarada por la aplicación.", c"", &CLIENT_IP, GucContext::Userset, GucFlags::default());
    GucRegistry::define_bool_guc(c"dbshield.log_activity", c"Registrar cada sentencia ejecutada (filas, tiempo, tablas).", c"", &LOG_ACTIVITY, GucContext::Suset, GucFlags::default());
    GucRegistry::define_int_guc(c"dbshield.large_read_rows", c"Filas a partir de las cuales un SELECT genera la alerta LECTURA_MASIVA (0 = nunca).", c"", &LARGE_READ_ROWS, 0, i32::MAX, GucContext::Suset, GucFlags::default());
    GucRegistry::define_bool_guc(c"dbshield.restaurando", c"Interno de DB-Shield (restauración de cuarentena).", c"", &RESTORING, GucContext::Suset, GucFlags::NO_SHOW_ALL);
    GucRegistry::define_string_guc(c"dbshield.control_url", c"URL de DB-Shield a la que se envían las alertas (https://db-shield.lat).", c"", &CONTROL_URL, GucContext::Sighup, GucFlags::default());
    GucRegistry::define_string_guc(c"dbshield.agent_key", c"Clave de esta base en DB-Shield.", c"", &AGENT_KEY, GucContext::Sighup, GucFlags::NO_SHOW_ALL | GucFlags::SUPERUSER_ONLY);
    GucRegistry::define_string_guc(c"dbshield.control_ca_file", c"CA propia de DB-Shield (opcional).", c"", &CONTROL_CA_FILE, GucContext::Sighup, GucFlags::default());
    // El proceso de fondo solo puede registrarse al cargar con shared_preload_libraries.
    let preload = unsafe { pg_sys::process_shared_preload_libraries_in_progress };
    let under_postmaster = unsafe { pg_sys::IsUnderPostmaster };
    pgrx::debug1!("dbshield: _PG_init (shared_preload_libraries en curso: {preload}, proceso hijo: {under_postmaster})");
    if preload {
        uplink::register();
    }
    unsafe {
        PREVIOUS_HOOK = pg_sys::post_parse_analyze_hook;
        pg_sys::post_parse_analyze_hook = Some(post_parse_analyze);
    }
    monitor::install();
}

// Auditoría y cuarentena (tablas, triggers y funciones SQL). Va al final del script de la
// extensión porque usa dbshield.suspicious_value.
pgrx::extension_sql_file!("../sql/auditoria_cuarentena.sql", name = "auditoria_cuarentena", finalize);

#[pg_guard]
unsafe extern "C-unwind" fn post_parse_analyze(
    pstate: *mut pg_sys::ParseState,
    query: *mut pg_sys::Query,
    jstate: *mut pg_sys::JumbleState,
) {
    if let Some(previous) = PREVIOUS_HOOK {
        previous(pstate, query, jstate);
    }
    if !ENABLED.get() || pstate.is_null() || query.is_null() {
        return;
    }
    // Solo sentencias que envía el cliente. El SQL interno de funciones y extensiones
    // tiene otro texto fuente y no se revisa (las funciones las crea el DBA).
    let source = (*pstate).p_sourcetext;
    if source.is_null() || source != pg_sys::debug_query_string || exempt() {
        return;
    }
    let text = CStr::from_ptr(source).to_string_lossy();
    let inspection = cached(source as usize, &text);
    let Some(rule) = inspection.rule else {
        if LOG_ALLOWED.get() {
            record(None, &text, &inspection);
        }
        return;
    };
    record(Some(rule), &text, &inspection);
    if mode_is_detect() {
        ereport!(
            WARNING,
            PgSqlErrorCode::ERRCODE_INSUFFICIENT_PRIVILEGE,
            format!("DB-Shield detectó una consulta peligrosa (modo detección). Regla: {}", rule.code())
        );
        return;
    }
    ereport!(
        ERROR,
        PgSqlErrorCode::ERRCODE_INSUFFICIENT_PRIVILEGE,
        format!("DB-Shield bloqueó la consulta. Regla: {}", rule.code()),
        "La consulta no se ejecutó. Protección dentro del motor (extensión dbshield)."
    );
}

fn cached(source: usize, text: &str) -> Inspection {
    let hash = fnv1a(text.as_bytes());
    if let Some(found) = LAST.with(|last| {
        last.borrow().as_ref().filter(|(s, h, _)| *s == source && *h == hash).map(|(_, _, i)| i.clone())
    }) {
        return found;
    }
    let inspection = inspect_text(text);
    LAST.with(|last| *last.borrow_mut() = Some((source, hash, inspection.clone())));
    inspection
}

/// Inspecciona un texto SQL con el analizador del servidor y las reglas del núcleo.
pub fn inspect_text(sql: &str) -> Inspection {
    if sql.len() > MAX_SQL_BYTES {
        return Inspection { rule: Some(Rule::ConsultaDemasiadoGrande), ..Default::default() };
    }
    match facts::facts_from_sql(sql) {
        Ok(facts) => inspect_facts(&facts, Engine::Postgres),
        Err(()) => Inspection { rule: Some(Rule::SqlInvalido), ..Default::default() },
    }
}

fn exempt() -> bool {
    unsafe {
        if EXEMPT_SUPERUSERS.get() && pg_sys::superuser() {
            return true;
        }
    }
    let Some(roles) = EXEMPT_ROLES.get() else { return false };
    let roles = roles.to_string_lossy();
    let user = events::session_user();
    roles.split(',').map(str::trim).any(|role| !role.is_empty() && role == user)
}

fn mode_is_detect() -> bool {
    MODE.get().is_some_and(|m| m.to_string_lossy().eq_ignore_ascii_case("detect"))
}

pub(crate) fn mode_name() -> &'static str {
    if mode_is_detect() { "detect" } else { "block" }
}

pub(crate) fn enabled() -> bool {
    ENABLED.get()
}

fn text_guc(setting: &GucSetting<Option<CString>>) -> Option<String> {
    setting.get().map(|v| v.to_string_lossy().trim().to_string()).filter(|v| !v.is_empty())
}

/// URL, clave y CA del enlace con db-shield.lat (`None` si no está configurado).
pub(crate) fn uplink_settings() -> Option<(String, String, Option<String>)> {
    Some((text_guc(&CONTROL_URL)?, text_guc(&AGENT_KEY)?, text_guc(&CONTROL_CA_FILE)))
}

/// Carpeta de eventos: la configurada o, si se usa el enlace con db-shield.lat y no se
/// configuró ninguna, `<datos>/dbshield_events` (privada del servidor PostgreSQL).
pub(crate) fn events_dir() -> Option<String> {
    if let Some(dir) = text_guc(&EVENTS_DIR) {
        return Some(dir);
    }
    text_guc(&CONTROL_URL)?;
    let data = unsafe { pg_sys::DataDir };
    if data.is_null() {
        return None;
    }
    let data = unsafe { CStr::from_ptr(data) }.to_string_lossy();
    Some(format!("{data}/dbshield_events"))
}

/// Contexto de la sesión declarado por la aplicación con `SET dbshield.*`.
fn session_context() -> AppContext {
    AppContext {
        app_user: APP_USER.get().map(|v| v.to_string_lossy().into_owned()).filter(|v| !v.is_empty()),
        client_ip: CLIENT_IP
            .get()
            .map(|v| v.to_string_lossy().into_owned())
            .filter(|v| v.parse::<std::net::IpAddr>().is_ok()),
        route: None,
    }
}

fn record(rule: Option<Rule>, text: &str, inspection: &Inspection) {
    let Some(dir) = events_dir() else {
        // Sin carpeta de eventos el bloqueo igual queda en el log del servidor.
        if let Some(rule) = rule {
            pgrx::log!("dbshield: consulta bloqueada; regla {} (sin dbshield.events_dir)", rule.code());
        }
        return;
    };
    let context = session_context().merged(&inspection.settings).merged(&context_from_comment(text));
    if let Err(error) = events::write(&dir, rule, &context, mode_is_detect(), None) {
        // Nunca se deja pasar una consulta peligrosa porque falle el registro; solo se avisa.
        pgrx::warning!("dbshield: no se pudo registrar el evento en {dir}: {error}");
    }
}

/// Estado del enlace según el proceso de fondo: "activo", "sin configurar" o el error.
fn uplink_status() -> String {
    if uplink_settings().is_none() {
        return "sin configurar".into();
    }
    let Some(dir) = events_dir() else { return "sin carpeta de eventos".into() };
    let path = std::path::Path::new(&dir).join(uplink::STATUS_FILE);
    let Ok(text) = std::fs::read_to_string(path) else { return "iniciando".into() };
    let Ok(status) = serde_json::from_str::<serde_json::Value>(&text) else { return "iniciando".into() };
    match status["error"].as_str() {
        Some(error) => format!("error: {error}"),
        None => format!("activo (último envío {})", status["lastOk"].as_str().unwrap_or("-")),
    }
}

fn fnv1a(bytes: &[u8]) -> u64 {
    bytes.iter().fold(0xcbf29ce484222325u64, |h, b| (h ^ *b as u64).wrapping_mul(0x100000001b3))
}

// ---------- Funciones SQL (CREATE EXTENSION dbshield) ----------

#[pg_schema]
mod dbshield {
    use pgrx::prelude::*;

    /// Regla que incumpliría `sql`, o NULL si está permitida. No ejecuta la consulta.
    #[pg_extern(immutable, parallel_safe)]
    fn inspect(sql: &str) -> Option<String> {
        super::inspect_text(sql).rule.map(|rule| rule.code().to_string())
    }

    /// Motivo por el que un valor sería enviado a cuarentena (inyección SQL o XSS), o NULL.
    #[pg_extern(immutable, parallel_safe)]
    fn suspicious_value(value: &str) -> Option<String> {
        super::suspicious::reason(value)
    }

    /// Estado de la protección en esta sesión.
    #[pg_extern]
    fn status() -> TableIterator<'static, (name!(setting, String), name!(value, String))> {
        let show = |b: bool| if b { "on" } else { "off" }.to_string();
        let text = |v: Option<std::ffi::CString>| v.map(|v| v.to_string_lossy().into_owned()).unwrap_or_default();
        let rows = vec![
            ("version".to_string(), env!("CARGO_PKG_VERSION").to_string()),
            ("enabled".to_string(), show(super::ENABLED.get())),
            ("mode".to_string(), text(super::MODE.get())),
            ("exempt_superusers".to_string(), show(super::EXEMPT_SUPERUSERS.get())),
            ("exempt_roles".to_string(), text(super::EXEMPT_ROLES.get())),
            ("events_dir".to_string(), super::events_dir().unwrap_or_default()),
            ("control_url".to_string(), text(super::CONTROL_URL.get())),
            ("uplink".to_string(), super::uplink_status()),
            ("log_activity".to_string(), show(super::LOG_ACTIVITY.get())),
            ("large_read_rows".to_string(), super::LARGE_READ_ROWS.get().to_string()),
            ("session_exempt".to_string(), show(super::exempt())),
            ("rules".to_string(), dbshield_core::Rule::ALL.len().to_string()),
        ];
        TableIterator::new(rows)
    }
}
