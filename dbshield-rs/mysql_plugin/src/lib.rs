//! # Plugin `dbshield` para MySQL 8.0 / 8.4
//!
//! DB-Shield dentro del motor de MySQL, igual que la extensión de PostgreSQL: **cualquier**
//! cliente que se conecte al 3306 pasa por las 10 reglas de `dbshield-core` antes de que
//! su sentencia se ejecute. Es un plugin de auditoría (API de auditoría de MySQL, versión
//! 0x0401): en `MYSQL_AUDIT_QUERY_START` decide y, si la consulta es peligrosa, la aborta
//! con el error 3164 y el nombre de la regla.
//!
//! ```sql
//! INSTALL PLUGIN dbshield SONAME 'dbshield.so';
//! ```
//!
//! Configuración en `/etc/mysql/dbshield.cnf` (o la ruta de `DBSHIELD_MYSQL_CONFIG`):
//!
//! ```text
//! mode = block                      # o detect
//! exempt_users = root               # usuarios que no se revisan (migraciones, DBA)
//! events_dir = /var/lib/mysql-files/dbshield_events
//! control_url = https://db-shield.lat
//! agent_key = dba_...
//! ```
//!
//! Un hilo del plugin envía los eventos a db-shield.lat con el enlace común. Nunca se guarda
//! el SQL. MariaDB no permite abortar consultas desde un plugin; ahí se usa el agente.

#![allow(non_upper_case_globals)]

use dbshield_core::{context_from_comment, AppContext, DecisionCache, Engine, Rule};
use dbshield_uplink::{connection_ids, pending, Backoff, Uplink, MAX_PENDING};
use serde_json::json;
use std::collections::HashMap;
use std::ffi::{c_char, c_int, c_uint, c_ulong, c_void, CString};
use std::fs;
use std::io::Write;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, OnceLock};
use std::thread::JoinHandle;
use std::time::{Duration, Instant, SystemTime};

// ---------- Estructuras de include/mysql/plugin.h y plugin_audit.h (8.0 y 8.4) ----------

const MYSQL_PLUGIN_INTERFACE_VERSION: c_int = 0x010B;
const MYSQL_AUDIT_INTERFACE_VERSION: c_int = 0x0401;
const MYSQL_AUDIT_PLUGIN: c_int = 5;
const PLUGIN_LICENSE_BSD: c_int = 2;
const CLASS_CONNECTION: c_int = 1;
const CLASS_QUERY: c_int = 9;
const CONNECT: c_int = 1;
const DISCONNECT: c_int = 2;
const CHANGE_USER: c_int = 4;
const QUERY_START: c_int = 1;
/// ER_AUDIT_API_ABORT: el servidor lo usa cuando un plugin de auditoría aborta un evento.
const ER_AUDIT_API_ABORT: c_uint = 3164;

#[repr(C)]
struct LexCString {
    str_: *const c_char,
    length: usize,
}

#[repr(C)]
struct EventConnection {
    subclass: c_int,
    status: c_int,
    connection_id: c_ulong,
    user: LexCString,
    priv_user: LexCString,
    external_user: LexCString,
    proxy_user: LexCString,
    host: LexCString,
    ip: LexCString,
    database: LexCString,
    connection_type: c_int,
}

#[repr(C)]
struct EventQuery {
    subclass: c_int,
    status: c_int,
    connection_id: c_ulong,
    sql_command_id: c_int,
    query: LexCString,
    query_charset: *const c_void,
}

#[repr(C)]
pub struct StMysqlAudit {
    interface_version: c_int,
    release_thd: Option<unsafe extern "C" fn(*mut c_void)>,
    event_notify: Option<unsafe extern "C" fn(*mut c_void, c_int, *const c_void) -> c_int>,
    class_mask: [c_ulong; 13],
}

#[repr(C)]
pub struct StMysqlPlugin {
    type_: c_int,
    info: *const c_void,
    name: *const c_char,
    author: *const c_char,
    descr: *const c_char,
    license: c_int,
    init: Option<unsafe extern "C" fn(*mut c_void) -> c_int>,
    check_uninstall: Option<unsafe extern "C" fn(*mut c_void) -> c_int>,
    deinit: Option<unsafe extern "C" fn(*mut c_void) -> c_int>,
    version: c_uint,
    status_vars: *const c_void,
    system_vars: *const c_void,
    reserved1: *const c_void,
    flags: c_ulong,
}

unsafe impl Sync for StMysqlAudit {}
unsafe impl Sync for StMysqlPlugin {}

/// `void my_message_sql(uint error, const char *str, myf flags)` (8.0 y 8.4): fija el error
/// de la sesión actual.
type MyMessageSql = unsafe extern "C" fn(error: c_uint, message: *const c_char, flags: c_int);

#[cfg(not(windows))]
extern "C" {
    /// En Linux el `.so` deja el símbolo sin resolver y lo enlaza el cargador contra mysqld.
    fn my_message_sql(error: c_uint, message: *const c_char, flags: c_int);
}

#[cfg(not(windows))]
fn message_sql() -> Option<MyMessageSql> {
    Some(my_message_sql)
}

#[cfg(windows)]
#[link(name = "kernel32")]
extern "system" {
    fn GetModuleHandleW(name: *const u16) -> *mut c_void;
    fn GetProcAddress(module: *mut c_void, name: *const c_char) -> *mut c_void;
}

/// En Windows una DLL no puede dejar símbolos sin resolver: se busca `my_message_sql` entre
/// las exportaciones de `mysqld.exe` (el módulo principal del proceso) al cargar el plugin.
/// Si no estuviera, se bloquea igual pero MySQL muestra su mensaje genérico de auditoría.
#[cfg(windows)]
fn message_sql() -> Option<MyMessageSql> {
    static FUNCTION: OnceLock<Option<MyMessageSql>> = OnceLock::new();
    *FUNCTION.get_or_init(|| unsafe {
        let module = GetModuleHandleW(std::ptr::null());
        if module.is_null() {
            return None;
        }
        let address = GetProcAddress(module, c"my_message_sql".as_ptr());
        (!address.is_null()).then(|| std::mem::transmute::<*mut c_void, MyMessageSql>(address))
    })
}

static AUDIT: StMysqlAudit = StMysqlAudit {
    interface_version: MYSQL_AUDIT_INTERFACE_VERSION,
    release_thd: None,
    event_notify: Some(notify),
    class_mask: {
        let mut mask = [0; 13];
        mask[CLASS_CONNECTION as usize] = (CONNECT | DISCONNECT | CHANGE_USER) as c_ulong;
        mask[CLASS_QUERY as usize] = QUERY_START as c_ulong;
        mask
    },
};

#[no_mangle]
pub static _mysql_plugin_interface_version_: c_int = MYSQL_PLUGIN_INTERFACE_VERSION;
#[no_mangle]
pub static _mysql_sizeof_struct_st_plugin_: c_int = std::mem::size_of::<StMysqlPlugin>() as c_int;
#[no_mangle]
pub static _mysql_plugin_declarations_: [StMysqlPlugin; 2] = [
    StMysqlPlugin {
        type_: MYSQL_AUDIT_PLUGIN,
        info: &AUDIT as *const StMysqlAudit as *const c_void,
        name: c"dbshield".as_ptr(),
        author: c"DB-Shield".as_ptr(),
        descr: c"DB-Shield: bloquea consultas peligrosas antes de ejecutarlas (Rust)".as_ptr(),
        license: PLUGIN_LICENSE_BSD,
        init: Some(plugin_init),
        check_uninstall: None,
        deinit: Some(plugin_deinit),
        version: 0x0200,
        status_vars: std::ptr::null(),
        system_vars: std::ptr::null(),
        reserved1: std::ptr::null(),
        flags: 0,
    },
    StMysqlPlugin {
        type_: 0,
        info: std::ptr::null(),
        name: std::ptr::null(),
        author: std::ptr::null(),
        descr: std::ptr::null(),
        license: 0,
        init: None,
        check_uninstall: None,
        deinit: None,
        version: 0,
        status_vars: std::ptr::null(),
        system_vars: std::ptr::null(),
        reserved1: std::ptr::null(),
        flags: 0,
    },
];

// ---------- Configuración ----------

#[derive(Clone, Debug, PartialEq)]
pub struct Config {
    pub detect_only: bool,
    pub exempt_users: Vec<String>,
    pub events_dir: PathBuf,
    pub control_url: Option<String>,
    pub agent_key: Option<String>,
    pub control_ca_file: Option<String>,
}

impl Default for Config {
    fn default() -> Self {
        Config {
            detect_only: false,
            exempt_users: vec!["root".into(), "mysql.session".into(), "mysql.sys".into(), "mysql.infoschema".into()],
            events_dir: default_events_dir(),
            control_url: None,
            agent_key: None,
            control_ca_file: None,
        }
    }
}

pub fn parse_config(text: &str) -> Config {
    let mut config = Config::default();
    for line in text.lines() {
        let line = line.split('#').next().unwrap_or("").trim();
        let Some((key, value)) = line.split_once('=') else { continue };
        let value = value.trim().trim_matches('"').trim_matches('\'').to_string();
        let optional = || Some(value.clone()).filter(|v| !v.is_empty());
        match key.trim() {
            "mode" => config.detect_only = value.eq_ignore_ascii_case("detect"),
            "exempt_users" => {
                config.exempt_users = value.split(',').map(|u| u.trim().to_string()).filter(|u| !u.is_empty()).collect()
            }
            "events_dir" => config.events_dir = PathBuf::from(value),
            "control_url" => config.control_url = optional(),
            "agent_key" => config.agent_key = optional(),
            "control_ca_file" => config.control_ca_file = optional(),
            _ => {}
        }
    }
    config
}

fn config_path() -> PathBuf {
    std::env::var("DBSHIELD_MYSQL_CONFIG").map(PathBuf::from).unwrap_or_else(|_| default_config_path())
}

#[cfg(not(windows))]
fn default_config_path() -> PathBuf {
    PathBuf::from("/etc/mysql/dbshield.cnf")
}

#[cfg(not(windows))]
fn default_events_dir() -> PathBuf {
    PathBuf::from("/var/lib/mysql-files/dbshield_events")
}

/// Carpeta de datos de la instancia: mysqld se cambia a su datadir al arrancar.
#[cfg(windows)]
fn windows_data_dir() -> PathBuf {
    std::env::current_dir().unwrap_or_else(|_| PathBuf::from("."))
}

/// Carpeta de la instancia en Windows (donde está `my.ini`). Con el instalador oficial el datadir
/// es `C:\ProgramData\MySQL\MySQL Server 8.x\Data`, así que la instancia es la carpeta de arriba.
#[cfg(windows)]
fn windows_instance_dir() -> Option<PathBuf> {
    windows_data_dir().parent().filter(|p| p.join("my.ini").is_file()).map(Path::to_path_buf)
}

/// `dbshield.cnf` junto a `my.ini` (`C:\ProgramData\MySQL\MySQL Server 8.x\dbshield.cnf`); si la
/// instancia no sigue esa estructura, en su carpeta de datos. Nunca la de otra instancia.
#[cfg(windows)]
fn default_config_path() -> PathBuf {
    let in_data = windows_data_dir().join("dbshield.cnf");
    match windows_instance_dir().map(|dir| dir.join("dbshield.cnf")) {
        Some(next_to_ini) if next_to_ini.is_file() || !in_data.is_file() => next_to_ini,
        _ => in_data,
    }
}

/// `C:\ProgramData\MySQL\MySQL Server 8.x\Uploads\dbshield_events` (la carpeta de
/// `secure_file_priv`, en la que el servicio de MySQL ya puede escribir). Fuera de esa
/// estructura, junto a la carpeta de datos. El instalador siempre escribe `events_dir`.
#[cfg(windows)]
fn default_events_dir() -> PathBuf {
    match windows_instance_dir() {
        Some(dir) => dir.join("Uploads").join("dbshield_events"),
        None => {
            let data = windows_data_dir();
            data.parent().map(|p| p.join("dbshield_events")).unwrap_or_else(|| data.join("dbshield_events"))
        }
    }
}

// ---------- Estado ----------

#[derive(Clone, Default)]
struct Session {
    user: String,
    host: String,
    database: String,
    context: AppContext,
}

struct State {
    config: Config,
    cache: DecisionCache,
    sessions: Mutex<HashMap<c_ulong, Session>>,
    stop: AtomicBool,
    uploader: Mutex<Option<JoinHandle<()>>>,
}

static STATE: OnceLock<State> = OnceLock::new();
static ACTIVE: AtomicBool = AtomicBool::new(false);

unsafe extern "C" fn plugin_init(_plugin: *mut c_void) -> c_int {
    catch_unwind(|| {
        let config = fs::read_to_string(config_path()).map(|t| parse_config(&t)).unwrap_or_default();
        let state = STATE.get_or_init(|| State {
            config: config.clone(),
            cache: DecisionCache::new(10_000),
            sessions: Mutex::new(HashMap::new()),
            stop: AtomicBool::new(false),
            uploader: Mutex::new(None),
        });
        state.stop.store(false, Ordering::SeqCst);
        if let Err(error) = fs::create_dir_all(state.config.events_dir.join("pending-history")) {
            eprintln!("[DB-Shield] No se pudo crear {}: {error}", state.config.events_dir.display());
        }
        if let (Some(url), Some(key)) = (&state.config.control_url, &state.config.agent_key) {
            match Uplink::new(url, key, state.config.control_ca_file.as_deref(), false) {
                Ok(uplink) => {
                    let handle = std::thread::Builder::new().name("dbshield-uplink".into()).spawn(move || run_uplink(uplink));
                    *state.uploader.lock().unwrap_or_else(|e| e.into_inner()) = handle.ok();
                }
                Err(error) => eprintln!("[DB-Shield] Enlace con DB-Shield sin configurar: {error}"),
            }
        }
        if message_sql().is_none() {
            eprintln!("[DB-Shield] mysqld no exporta my_message_sql: los bloqueos usarán el mensaje genérico de MySQL.");
        }
        ACTIVE.store(true, Ordering::SeqCst);
        eprintln!(
            "[DB-Shield] Plugin activo (modo {}, {} usuarios exentos, 10 reglas).",
            if state.config.detect_only { "detección" } else { "bloqueo" },
            state.config.exempt_users.len()
        );
        0
    })
    .unwrap_or(1)
}

unsafe extern "C" fn plugin_deinit(_plugin: *mut c_void) -> c_int {
    ACTIVE.store(false, Ordering::SeqCst);
    if let Some(state) = STATE.get() {
        state.stop.store(true, Ordering::SeqCst);
        if let Some(handle) = state.uploader.lock().unwrap_or_else(|e| e.into_inner()).take() {
            let _ = handle.join();
        }
    }
    0
}

unsafe fn text(value: &LexCString) -> String {
    if value.str_.is_null() || value.length == 0 {
        return String::new();
    }
    String::from_utf8_lossy(std::slice::from_raw_parts(value.str_ as *const u8, value.length)).into_owned()
}

unsafe extern "C" fn notify(_thd: *mut c_void, class: c_int, event: *const c_void) -> c_int {
    if event.is_null() || !ACTIVE.load(Ordering::Relaxed) {
        return 0;
    }
    // Nunca se deja que un error del plugin tumbe el servidor; si algo falla, la consulta sigue.
    catch_unwind(AssertUnwindSafe(|| match class {
        CLASS_CONNECTION => {
            on_connection(&*(event as *const EventConnection));
            0
        }
        CLASS_QUERY => on_query(&*(event as *const EventQuery)),
        _ => 0,
    }))
    .unwrap_or(0)
}

unsafe fn on_connection(event: &EventConnection) {
    let Some(state) = STATE.get() else { return };
    let mut sessions = state.sessions.lock().unwrap_or_else(|e| e.into_inner());
    match event.subclass {
        DISCONNECT => {
            sessions.remove(&event.connection_id);
        }
        CONNECT | CHANGE_USER if event.status == 0 => {
            let user = Some(text(&event.priv_user)).filter(|u| !u.is_empty()).unwrap_or_else(|| text(&event.user));
            let ip = text(&event.ip);
            sessions.insert(
                event.connection_id,
                Session {
                    user,
                    host: if ip.is_empty() { text(&event.host) } else { ip },
                    database: text(&event.database),
                    context: AppContext::default(),
                },
            );
        }
        _ => {}
    }
}

unsafe fn on_query(event: &EventQuery) -> c_int {
    if event.subclass != QUERY_START {
        return 0;
    }
    let Some(state) = STATE.get() else { return 0 };
    let sql = text(&event.query);
    if sql.trim().is_empty() {
        return 0;
    }
    let session = state.sessions.lock().unwrap_or_else(|e| e.into_inner()).get(&event.connection_id).cloned();
    // Conexiones abiertas antes de instalar el plugin (por ejemplo la del DBA que ejecutó
    // INSTALL PLUGIN): no se conoce su usuario, así que no se revisan. La aplicación queda
    // protegida en cuanto su pool vuelve a conectar.
    let Some(session) = session else { return 0 };
    if state.config.exempt_users.iter().any(|u| u == &session.user) {
        return 0;
    }
    let lowered = sql.trim_start().to_ascii_lowercase();
    if lowered.starts_with("use ") {
        let database = sql.trim_start()[4..].trim().trim_matches('`').trim_end_matches(';').to_string();
        if let Some(s) = state.sessions.lock().unwrap_or_else(|e| e.into_inner()).get_mut(&event.connection_id) {
            s.database = database;
        }
        return 0;
    }
    let inspection = state.cache.inspect(&sql, Engine::MySql);
    if !inspection.blocked() && !inspection.settings.is_empty() {
        if let Some(s) = state.sessions.lock().unwrap_or_else(|e| e.into_inner()).get_mut(&event.connection_id) {
            s.context = s.context.merged(&inspection.settings);
        }
    }
    let Some(rule) = inspection.rule else { return 0 };
    let context = session.context.merged(&context_from_comment(&sql));
    if let Err(error) = write_event(&state.config, &session, rule, &context) {
        eprintln!("[DB-Shield] No se pudo registrar el evento: {error}");
    }
    if state.config.detect_only {
        return 0;
    }
    if let (Some(message_sql), Ok(message)) =
        (message_sql(), CString::new(format!("DB-Shield: consulta bloqueada. Regla: {}", rule.code())))
    {
        message_sql(ER_AUDIT_API_ABORT, message.as_ptr(), 0);
    }
    1
}

/// Mismo formato que el agente y la extensión de PostgreSQL. Sin SQL.
fn write_event(config: &Config, session: &Session, rule: Rule, context: &AppContext) -> std::io::Result<()> {
    let queue = config.events_dir.join("pending-history");
    fs::create_dir_all(&queue)?;
    if fs::read_dir(&queue)?.take(MAX_PENDING).count() >= MAX_PENDING {
        return Err(std::io::Error::other("cola de eventos llena (DB-Shield no responde)"));
    }
    let id = uuid::Uuid::new_v4().to_string();
    let mut event = json!({
        "id": id,
        "database": session.database,
        "username": session.user,
        "origin": session.host,
        "rule": rule.code(),
        "decision": if config.detect_only { "allowed" } else { "blocked" },
        "timestamp": humantime::format_rfc3339_micros(SystemTime::now()).to_string(),
        "engine": "mysql",
        "agent": "mysql-plugin",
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
    let temp = queue.join(format!("{id}.tmp"));
    {
        let mut file = fs::File::create(&temp)?;
        file.write_all(event.to_string().as_bytes())?;
        file.sync_all()?;
    }
    fs::rename(temp, queue.join(format!("{id}.json")))
}

/// Hilo del plugin: envía los eventos a db-shield.lat (cada 2 s) y el latido (cada 10 s).
/// Si el panel falla o rechaza la clave, espera cada vez más entre intentos (hasta ~5 min) en
/// lugar de insistir cada 2 s; los eventos esperan en disco y salen al volver el enlace.
fn run_uplink(uplink: Uplink) {
    let Some(state) = STATE.get() else { return };
    let dir = state.config.events_dir.clone();
    let mut connection: Option<i64> = None;
    let mut last_config = Instant::now() - Duration::from_secs(120);
    let mut last_heartbeat = Instant::now() - Duration::from_secs(120);
    let mut failing: Option<String> = None;
    let mut backoff = Backoff::new();
    while !state.stop.load(Ordering::SeqCst) {
        if backoff.ready() {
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
            // Tras un fallo no se hacen más llamadas en esta vuelta: una clave inválida cuesta
            // una sola petición por intento.
            if errors.is_empty() && connection.is_some() {
                if let Err(e) = uplink.upload_events(&dir, connection) {
                    errors.push(format!("eventos: {e}"));
                }
            }
            if errors.is_empty() && last_heartbeat.elapsed() >= Duration::from_secs(10) {
                last_heartbeat = Instant::now();
                let body = json!({
                    "version": env!("CARGO_PKG_VERSION"),
                    "kind": "mysql-plugin",
                    "engine": "mysql",
                    "mode": if state.config.detect_only { "detect" } else { "block" },
                    "enabled": ACTIVE.load(Ordering::Relaxed),
                    "pendingEvents": pending(&dir).len(),
                });
                if let Err(e) = uplink.heartbeat(&body) {
                    errors.push(format!("latido: {e}"));
                }
            }
            let now = (!errors.is_empty()).then(|| errors.join("; "));
            match &now {
                Some(e) => {
                    let wait = backoff.failure();
                    // Se avisa al cambiar el error y luego solo de vez en cuando (no llenar el log).
                    if now != failing || backoff.failures() % 10 == 0 {
                        eprintln!(
                            "[DB-Shield] Sin enlace con DB-Shield ({e}); los eventos se guardan en disco. \
                             Intento {} sin éxito; el próximo en {} s.",
                            backoff.failures(),
                            wait.as_secs()
                        );
                    }
                }
                None => {
                    if failing.is_some() {
                        eprintln!("[DB-Shield] Enlace con DB-Shield activo.");
                    }
                    backoff.success();
                }
            }
            failing = now;
        }
        for _ in 0..20 {
            if state.stop.load(Ordering::SeqCst) {
                return;
            }
            std::thread::sleep(Duration::from_millis(100));
        }
    }
}

/// Para las pruebas: ruta de la cola.
pub fn queue_dir(dir: &Path) -> PathBuf {
    dir.join("pending-history")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn layout_matches_mysql_headers() {
        // Tamaños de las estructuras en x86_64 según plugin.h y plugin_audit.h (8.0 / 8.4).
        // `unsigned long` mide 8 bytes en Linux (LP64) y 4 en Windows (LLP64). En
        // st_mysql_plugin y mysql_event_connection el relleno lo absorbe; en
        // st_mysql_audit (class_mask) y mysql_event_query (sql_command_id sube 4 bytes) no.
        assert_eq!(std::mem::size_of::<StMysqlPlugin>(), 112);
        assert_eq!(std::mem::offset_of!(StMysqlPlugin, flags), 104);
        assert_eq!(std::mem::size_of::<LexCString>(), 16);
        assert_eq!(std::mem::offset_of!(EventQuery, connection_id), 8);
        assert_eq!(std::mem::offset_of!(EventConnection, user), 16);
        assert_eq!(std::mem::offset_of!(EventConnection, connection_type), 128);
        assert_eq!(std::mem::size_of::<EventConnection>(), 136);
        assert_eq!(std::mem::offset_of!(StMysqlAudit, class_mask), 24);
        #[cfg(not(windows))]
        {
            assert_eq!(std::mem::offset_of!(EventQuery, sql_command_id), 16);
            assert_eq!(std::mem::offset_of!(EventQuery, query), 24);
            assert_eq!(std::mem::size_of::<EventQuery>(), 48);
            assert_eq!(std::mem::size_of::<StMysqlAudit>(), 128);
        }
        #[cfg(windows)]
        {
            assert_eq!(std::mem::offset_of!(EventQuery, sql_command_id), 12);
            assert_eq!(std::mem::offset_of!(EventQuery, query), 16);
            assert_eq!(std::mem::size_of::<EventQuery>(), 40);
            assert_eq!(std::mem::size_of::<StMysqlAudit>(), 80);
        }
    }

    #[test]
    fn config_file() {
        let config = parse_config(
            "# DB-Shield\nmode = detect\nexempt_users = root, migrador\nevents_dir=/tmp/x\ncontrol_url = https://db-shield.lat\nagent_key='dba_x'\n",
        );
        assert!(config.detect_only);
        assert_eq!(config.exempt_users, vec!["root", "migrador"]);
        assert_eq!(config.events_dir, PathBuf::from("/tmp/x"));
        assert_eq!(config.control_url.as_deref(), Some("https://db-shield.lat"));
        assert_eq!(config.agent_key.as_deref(), Some("dba_x"));
        assert_eq!(parse_config(""), Config::default());
    }
}
