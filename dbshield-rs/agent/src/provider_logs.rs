//! Detección por logs del proveedor (respaldo). Lo que pasa por el agente ya se revisó; los
//! logs de la base (pgAudit, `log_statement`, log general o de auditoría de MySQL/MariaDB,
//! también vía CloudWatch, Azure Monitor o Cloud Logging) muestran lo que **no** pasó:
//!
//! - **Consultas que incumplen una regla.** El agente nunca deja llegar una consulta
//!   bloqueada a la base, así que si aparece en el log, entró por otro camino.
//! - **Conexiones desde un origen que no es el agente** (`AGENT_EGRESS_IPS`): alguien se
//!   conectó directo a la base, aunque sus consultas parezcan normales.
//!
//! Llega tarde (la consulta ya se ejecutó), así que es detección, no bloqueo. El SQL de
//! los logs se analiza en memoria y se descarta: los hallazgos solo llevan la regla, el
//! usuario, la base y el origen.

use dbshield_core::{DecisionCache, Engine};
use regex::Regex;
use serde_json::Value;
use std::collections::{HashMap, HashSet};
use std::sync::OnceLock;

/// Máximo de hallazgos distintos por lote (cada uno es un evento).
pub const MAX_FINDINGS: usize = 200;
/// Regla propia de esta detección (no es una de las 10 del núcleo).
pub const DIRECT_CONNECTION: &str = "CONEXION_DIRECTA";
/// Lo que el agente envía a la base en lugar de una consulta bloqueada.
const AGENT_REPLACEMENT: &str = "DBSHIELD BLOCKED POLICY";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Format {
    /// Log de PostgreSQL (stderr/csvlog de RDS, Azure, Cloud SQL), con o sin pgAudit.
    Postgres,
    /// Log general de MySQL/MariaDB (`general_log`).
    MySqlGeneral,
    /// Plugin de auditoría de MariaDB/RDS (`server_audit`, CSV).
    MySqlAudit,
}

impl Format {
    pub fn parse(name: &str) -> Option<Format> {
        match name {
            "postgres" | "postgresql" | "pgaudit" => Some(Format::Postgres),
            "mysql-general" | "general" => Some(Format::MySqlGeneral),
            "mysql-audit" | "mariadb-audit" | "audit" => Some(Format::MySqlAudit),
            _ => None,
        }
    }
}

pub struct ScanConfig {
    /// IPs desde las que se conecta DB-Shield (el agente y el backend). Vacío: no se revisa el origen.
    pub trusted_origins: Vec<String>,
    /// Usuarios internos del proveedor (rdsadmin, azure_superuser...).
    pub ignore_users: Vec<String>,
}

impl ScanConfig {
    pub fn from_env() -> ScanConfig {
        let list = |name: &str, default: &str| -> Vec<String> {
            std::env::var(name)
                .unwrap_or_else(|_| default.to_string())
                .split(',')
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .collect()
        };
        ScanConfig {
            trusted_origins: list("AGENT_EGRESS_IPS", ""),
            ignore_users: list("PROVIDER_LOG_IGNORE_USERS", "rdsadmin,rdsrepladmin,azure_superuser,azuresu,cloudsqladmin,cloudsqlagent,mysql.session,event_scheduler"),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Hash)]
pub struct Finding {
    pub rule: String,
    pub user: String,
    pub database: String,
    pub origin: String,
}

#[derive(Debug, Default)]
pub struct Scan {
    pub lines: usize,
    pub statements: usize,
    pub findings: Vec<Finding>,
    /// Hallazgos repetidos que no se listan aparte (misma regla, usuario y origen).
    pub repeated: usize,
}

/// Una sentencia (o conexión) extraída del log.
#[derive(Default, Clone)]
struct Session {
    user: Option<String>,
    database: Option<String>,
    origin: Option<String>,
}

struct Collector<'a> {
    engine: Engine,
    config: &'a ScanConfig,
    cache: &'a DecisionCache,
    scan: Scan,
    seen: HashSet<Finding>,
}

impl Collector<'_> {
    fn statement(&mut self, session: &Session, sql: &str) {
        let sql = sql.trim();
        if sql.is_empty() || sql.starts_with(AGENT_REPLACEMENT) {
            return;
        }
        if self.ignored(session) {
            return;
        }
        self.scan.statements += 1;
        self.connection(session);
        if let Some(rule) = self.cache.inspect(sql, self.engine).rule {
            self.push(rule.code(), session);
        }
    }

    /// Conexión (o sentencia) desde un origen que no es DB-Shield.
    fn connection(&mut self, session: &Session) {
        if self.config.trusted_origins.is_empty() || self.ignored(session) {
            return;
        }
        if let Some(origin) = &session.origin {
            if !is_local(origin) && !self.config.trusted_origins.iter().any(|t| t == origin) {
                self.push(DIRECT_CONNECTION, session);
            }
        }
    }

    fn ignored(&self, session: &Session) -> bool {
        session.user.as_ref().is_some_and(|u| self.config.ignore_users.iter().any(|i| i == u))
    }

    fn push(&mut self, rule: &str, session: &Session) {
        let finding = Finding {
            rule: rule.to_string(),
            user: session.user.clone().unwrap_or_default(),
            database: session.database.clone().unwrap_or_default(),
            origin: session.origin.clone().unwrap_or_default(),
        };
        if self.seen.contains(&finding) || self.scan.findings.len() >= MAX_FINDINGS {
            self.scan.repeated += 1;
            return;
        }
        self.seen.insert(finding.clone());
        self.scan.findings.push(finding);
    }
}

/// Conexiones locales del propio servidor (mantenimiento, socket Unix): no son un desvío.
fn is_local(origin: &str) -> bool {
    matches!(origin, "127.0.0.1" | "::1" | "localhost" | "[local]" | "")
}

pub fn scan(text: &str, format: Format, engine: Engine, config: &ScanConfig, cache: &DecisionCache) -> Scan {
    let lines = unwrap_json(text);
    let mut collector = Collector { engine, config, cache, scan: Scan::default(), seen: HashSet::new() };
    collector.scan.lines = lines.len();
    match format {
        Format::Postgres => postgres(&lines, &mut collector),
        Format::MySqlGeneral => mysql_general(&lines, &mut collector),
        Format::MySqlAudit => mysql_audit(&lines, &mut collector),
    }
    collector.scan
}

/// Saca el texto de las envolturas JSON de la nube: CloudWatch (`logEvents[].message`),
/// Cloud Logging (`textPayload`, `jsonPayload.message`), Azure (`properties.message`,
/// `records[]`) o JSON por línea (`message`, `log`). Las líneas que no son JSON pasan igual.
fn unwrap_json(text: &str) -> Vec<String> {
    fn messages(value: &Value, out: &mut Vec<String>) {
        if let Some(list) = value.get("logEvents").or_else(|| value.get("records")).and_then(Value::as_array) {
            for item in list {
                messages(item, out);
            }
            return;
        }
        if let Some(list) = value.as_array() {
            for item in list {
                messages(item, out);
            }
            return;
        }
        let text = value
            .get("message")
            .or_else(|| value.get("textPayload"))
            .or_else(|| value.pointer("/jsonPayload/message"))
            .or_else(|| value.pointer("/properties/message"))
            .or_else(|| value.get("log"))
            .and_then(Value::as_str);
        if let Some(text) = text {
            out.extend(text.lines().map(str::to_string));
        }
    }
    let mut out = Vec::new();
    let trimmed = text.trim_start();
    // Un documento JSON completo (p. ej. el lote de CloudWatch) o JSON por línea.
    if trimmed.starts_with('{') || trimmed.starts_with('[') {
        if let Ok(value) = serde_json::from_str::<Value>(trimmed) {
            messages(&value, &mut out);
            return out;
        }
    }
    for line in text.lines() {
        let t = line.trim_start();
        if t.starts_with('{') {
            if let Ok(value) = serde_json::from_str::<Value>(t) {
                messages(&value, &mut out);
                continue;
            }
        }
        out.push(line.to_string());
    }
    out
}

struct PgPatterns {
    level: Regex,
    pid: Regex,
    user_db: Regex,
    remote: Regex,
    kv_user: Regex,
    kv_db: Regex,
    kv_client: Regex,
    received: Regex,
    authorized: Regex,
    statement: Regex,
}

fn pg_patterns() -> &'static PgPatterns {
    static P: OnceLock<PgPatterns> = OnceLock::new();
    P.get_or_init(|| PgPatterns {
        level: Regex::new(r"(?:^|[\s:\-\]])(LOG|STATEMENT|ERROR|FATAL|DETAIL|HINT|WARNING|NOTICE|PANIC|INFO|DEBUG\d?|CONTEXT):\s+").unwrap(),
        pid: Regex::new(r"\[(\d+)\]").unwrap(),
        user_db: Regex::new(r"([A-Za-z0-9_.$\-]+|\[unknown\])@([A-Za-z0-9_.$\-]+|\[unknown\])").unwrap(),
        remote: Regex::new(r"(\d{1,3}(?:\.\d{1,3}){3}|[0-9A-Fa-f]*:[0-9A-Fa-f:]+)\(\d+\)").unwrap(),
        kv_user: Regex::new(r"\buser=([^\s,]+)").unwrap(),
        kv_db: Regex::new(r"\bdb=([^\s,]+)").unwrap(),
        kv_client: Regex::new(r"\b(?:client|host)=([^\s,]+)").unwrap(),
        received: Regex::new(r"^connection received: host=([^\s]+)").unwrap(),
        authorized: Regex::new(r"^connection authorized: user=(\S+)(?: database=(\S+))?").unwrap(),
        statement: Regex::new(r"^(?:duration: [\d.]+ ms\s+)?(?:statement|execute [^:]*|bind [^:]*):\s").unwrap(),
    })
}

/// Una entrada de PostgreSQL puede ocupar varias líneas: las siguientes empiezan con tab.
fn pg_entries(lines: &[String]) -> Vec<String> {
    let mut entries: Vec<String> = Vec::new();
    for line in lines {
        if line.starts_with('\t') && !entries.is_empty() {
            let last = entries.last_mut().unwrap();
            last.push('\n');
            last.push_str(&line[1..]);
        } else if !line.trim().is_empty() {
            entries.push(line.clone());
        }
    }
    entries
}

fn postgres(lines: &[String], out: &mut Collector) {
    let p = pg_patterns();
    let mut sessions: HashMap<String, Session> = HashMap::new();
    for entry in pg_entries(lines) {
        let Some(level) = p.level.captures(&entry) else { continue };
        let (prefix, message) = (&entry[..level.get(0).unwrap().start()], &entry[level.get(0).unwrap().end()..]);
        // STATEMENT: acompaña a un error (la consulta falló y ya se registró con `statement:`).
        if &level[1] != "LOG" {
            continue;
        }
        let pid = p.pid.captures(prefix).map(|c| c[1].to_string()).unwrap_or_default();
        let mut session = sessions.get(&pid).cloned().unwrap_or_default();
        if let Some(c) = p.user_db.captures(prefix) {
            if &c[1] != "[unknown]" {
                session.user = Some(c[1].to_string());
            }
            if &c[2] != "[unknown]" {
                session.database = Some(c[2].to_string());
            }
        }
        if let Some(c) = p.kv_user.captures(prefix) {
            session.user = Some(c[1].to_string());
        }
        if let Some(c) = p.kv_db.captures(prefix) {
            session.database = Some(c[1].to_string());
        }
        if let Some(c) = p.remote.captures(prefix).or_else(|| p.kv_client.captures(prefix)) {
            session.origin = Some(c[1].to_string());
        }
        if let Some(c) = p.received.captures(message) {
            session.origin = Some(c[1].to_string());
        } else if let Some(c) = p.authorized.captures(message) {
            session.user = Some(c[1].to_string());
            if let Some(db) = c.get(2) {
                session.database = Some(db.as_str().to_string());
            }
            out.connection(&session);
        } else if let Some(rest) = message.strip_prefix("AUDIT: ") {
            if let Some(sql) = pgaudit_statement(rest) {
                out.statement(&session, &sql);
            }
        } else if let Some(m) = p.statement.find(message) {
            out.statement(&session, &message[m.end()..]);
        }
        if !pid.is_empty() {
            sessions.insert(pid, session);
        }
    }
}

/// pgAudit: `SESSION,1,1,READ,SELECT,,,"SELECT ...",<not logged>` → la sentencia (campo 8).
fn pgaudit_statement(csv: &str) -> Option<String> {
    let fields = parse_csv(csv);
    let sql = fields.get(7)?.trim();
    // Con pgaudit.log_statement_once=on las líneas siguientes de la misma sentencia vienen vacías.
    (!sql.is_empty() && sql != "<previously logged>").then(|| sql.to_string())
}

fn parse_csv(line: &str) -> Vec<String> {
    let mut fields = Vec::new();
    let mut field = String::new();
    let mut chars = line.chars().peekable();
    let mut quoted = false;
    while let Some(c) = chars.next() {
        match (c, quoted) {
            ('"', false) if field.is_empty() => quoted = true,
            ('"', true) if chars.peek() == Some(&'"') => {
                chars.next();
                field.push('"');
            }
            ('"', true) => quoted = false,
            (',', false) => fields.push(std::mem::take(&mut field)),
            (c, _) => field.push(c),
        }
    }
    fields.push(field);
    fields
}

fn mysql_general(lines: &[String], out: &mut Collector) {
    static HEAD: OnceLock<Regex> = OnceLock::new();
    static CONNECT: OnceLock<Regex> = OnceLock::new();
    let head = HEAD.get_or_init(|| {
        Regex::new(r"^(?:\d{4}-\d{2}-\d{2}T\S+|\d{6}\s+\d{1,2}:\d{2}:\d{2})?\s*(\d+)\s+(Connect|Query|Prepare|Execute|Init DB|Quit|Close stmt|Reset stmt|Change user|Field List|Statistics|Ping|Binlog Dump|Kill|Shutdown)\t?(.*)$").unwrap()
    });
    let connect = CONNECT.get_or_init(|| Regex::new(r"^(\S+?)@(\S+?)(?: on (\S*))?(?: using .*)?$").unwrap());

    // Agrupa las líneas de continuación (consultas de varias líneas).
    let mut entries: Vec<(String, String, String)> = Vec::new();
    for line in lines {
        if let Some(c) = head.captures(line) {
            entries.push((c[1].to_string(), c[2].to_string(), c[3].to_string()));
        } else if let Some(last) = entries.last_mut() {
            if !line.starts_with("Tcp port") && !line.starts_with("Time ") && !line.contains("started with:") {
                last.2.push('\n');
                last.2.push_str(line);
            }
        }
    }
    let mut sessions: HashMap<String, Session> = HashMap::new();
    for (thread, command, argument) in entries {
        let session = sessions.entry(thread).or_default();
        match command.as_str() {
            "Connect" | "Change user" => {
                if let Some(c) = connect.captures(argument.trim()) {
                    session.user = Some(c[1].to_string());
                    session.origin = Some(c[2].to_string());
                    session.database = c.get(3).map(|d| d.as_str().to_string()).filter(|d| !d.is_empty());
                }
                let snapshot = session.clone();
                out.connection(&snapshot);
            }
            "Init DB" => session.database = Some(argument.trim().to_string()),
            // Execute repite la plantilla de Prepare con los valores ya puestos: se revisa Prepare.
            "Query" | "Prepare" => {
                let snapshot = session.clone();
                out.statement(&snapshot, &argument);
            }
            "Binlog Dump" | "Shutdown" | "Kill" => {
                let snapshot = session.clone();
                out.push(dbshield_core::Rule::OperacionNoPermitida.code(), &snapshot);
            }
            _ => {}
        }
    }
}

/// `server_audit` (MariaDB, RDS MySQL): `fecha,servidor,usuario,host,conexión,consulta,OPERACIÓN,base,'objeto',código`.
fn mysql_audit(lines: &[String], out: &mut Collector) {
    for line in lines {
        let parts: Vec<&str> = line.splitn(9, ',').collect();
        if parts.len() < 9 {
            continue;
        }
        let session = Session {
            user: Some(parts[2].to_string()).filter(|s| !s.is_empty()),
            database: Some(parts[7].to_string()).filter(|s| !s.is_empty()),
            origin: Some(parts[3].to_string()).filter(|s| !s.is_empty()),
        };
        match parts[6] {
            "CONNECT" => out.connection(&session),
            "QUERY" | "QUERY_DML" | "QUERY_DDL" | "QUERY_DCL" | "QUERY_DML_NO_SELECT" => {
                // 'objeto',código → se quita el código final y las comillas.
                let rest = parts[8];
                let object = rest.rsplit_once(',').map_or(rest, |(o, _)| o);
                let sql = object.strip_prefix('\'').and_then(|o| o.strip_suffix('\'')).unwrap_or(object);
                out.statement(&session, &sql.replace("\\'", "'").replace("\\\\", "\\").replace("\\n", "\n"));
            }
            _ => {}
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn run(text: &str, format: Format, engine: Engine, trusted: &[&str]) -> Scan {
        let config = ScanConfig {
            trusted_origins: trusted.iter().map(|s| s.to_string()).collect(),
            ignore_users: vec!["rdsadmin".into()],
        };
        scan(text, format, engine, &config, &DecisionCache::new(100))
    }

    fn rules(scan: &Scan) -> Vec<&str> {
        scan.findings.iter().map(|f| f.rule.as_str()).collect()
    }

    #[test]
    fn rds_postgres_log() {
        let log = "\
2026-11-30 12:00:00 UTC:10.0.0.9(5432):[unknown]@[unknown]:[101]:LOG:  connection received: host=10.0.0.9 port=5432
2026-11-30 12:00:00 UTC:10.0.0.9(5432):app@ventas:[101]:LOG:  connection authorized: user=app database=ventas
2026-11-30 12:00:01 UTC:10.0.0.9(5432):app@ventas:[101]:LOG:  statement: SELECT nombre FROM clientes WHERE id = 1
2026-11-30 12:00:02 UTC:10.0.0.9(5432):app@ventas:[101]:LOG:  statement: SELECT * FROM clientes
\tWHERE id = 0 OR 1=1
2026-11-30 12:00:03 UTC:10.0.0.9(5432):app@ventas:[101]:LOG:  execute <unnamed>: DELETE FROM clientes
2026-11-30 12:00:04 UTC:10.0.0.9(5432):app@ventas:[101]:ERROR:  syntax error
2026-11-30 12:00:04 UTC:10.0.0.9(5432):app@ventas:[101]:STATEMENT:  SELECT 1 UNION SELECT 2
2026-11-30 12:00:05 UTC:203.0.113.5(1111):app@ventas:[102]:LOG:  statement: DBSHIELD BLOCKED POLICY
2026-11-30 12:00:06 UTC:127.0.0.1(1):rdsadmin@rdsadmin:[103]:LOG:  statement: SELECT pg_sleep(1)
";
        let scan = run(log, Format::Postgres, Engine::Postgres, &["203.0.113.5"]);
        assert_eq!(rules(&scan), vec!["CONEXION_DIRECTA", "TAUTOLOGIA_OR", "ESCRITURA_SIN_FILTRO"]);
        let f = &scan.findings[1];
        assert_eq!((f.user.as_str(), f.database.as_str(), f.origin.as_str()), ("app", "ventas", "10.0.0.9"));
        assert_eq!(scan.statements, 3);
    }

    #[test]
    fn pgaudit_and_default_prefix() {
        let log = "\
2026-11-30 12:00:00.000 UTC [77] LOG:  connection received: host=172.18.0.4 port=40000
2026-11-30 12:00:00.001 UTC [77] LOG:  connection authorized: user=app database=ventas application_name=psql
2026-11-30 12:00:01.000 UTC [77] LOG:  AUDIT: SESSION,1,1,READ,SELECT,,,\"SELECT a FROM t WHERE b = 'x' OR 'a'='a'\",<not logged>
2026-11-30 12:00:01.000 UTC [77] LOG:  AUDIT: SESSION,2,1,FUNCTION,SELECT,,,\"SELECT pg_read_file('/etc/passwd')\",<not logged>
2026-11-30 12:00:01.000 UTC [77] LOG:  AUDIT: SESSION,3,1,READ,SELECT,,,\"SELECT \"\"col\"\" FROM t WHERE id = 1\",<not logged>
";
        let scan = run(log, Format::Postgres, Engine::Postgres, &[]);
        assert_eq!(rules(&scan), vec!["TAUTOLOGIA_OR", "FUNCION_PELIGROSA"]);
        assert_eq!(scan.findings[0].origin, "172.18.0.4");
        assert_eq!(scan.findings[0].user, "app");
    }

    #[test]
    fn cloud_wrappers() {
        let cloudwatch = r#"{"messageType":"DATA_MESSAGE","logGroup":"/aws/rds/instance/db/postgresql","logEvents":[
            {"id":"1","timestamp":1,"message":"2026-11-30 12:00:00 UTC:10.0.0.9(1):app@ventas:[5]:LOG:  statement: SELECT 1 UNION SELECT 2"}]}"#;
        assert_eq!(rules(&run(cloudwatch, Format::Postgres, Engine::Postgres, &[])), vec!["UNION_NO_PERMITIDO"]);
        let gcp = "{\"textPayload\":\"2026-11-30 12:00:00.000 UTC [9]: [1-1] db=ventas,user=app LOG:  statement: SELECT pg_sleep(9)\"}\n";
        let scan = run(gcp, Format::Postgres, Engine::Postgres, &[]);
        assert_eq!(rules(&scan), vec!["FUNCION_PELIGROSA"]);
        assert_eq!(scan.findings[0].user, "app");
        let azure = r#"{"records":[{"category":"PostgreSQLLogs","properties":{"message":"2026-11-30 12:00:00 UTC-1-LOG:  statement: DELETE FROM t"}}]}"#;
        assert_eq!(rules(&run(azure, Format::Postgres, Engine::Postgres, &[])), vec!["ESCRITURA_SIN_FILTRO"]);
    }

    #[test]
    fn mysql_general_log() {
        let log = "\
/usr/sbin/mysqld, Version: 8.0.40 (MySQL Community Server - GPL). started with:
Tcp port: 3306  Unix socket: /var/run/mysqld/mysqld.sock
Time                 Id Command    Argument
2026-11-30T12:00:00.000000Z\t   12 Connect\tapp@10.0.0.7 on ventas using TCP/IP
2026-11-30T12:00:00.100000Z\t   12 Query\tSELECT nombre FROM clientes WHERE id = 1
2026-11-30T12:00:00.200000Z\t   12 Query\tSELECT * FROM clientes
WHERE id = 0 || 1=1
2026-11-30T12:00:00.300000Z\t   12 Prepare\tSELECT SLEEP(?)
2026-11-30T12:00:00.300000Z\t   12 Execute\tSELECT SLEEP(5)
2026-11-30T12:00:00.400000Z\t   13 Connect\tapp@10.0.0.1 on ventas using TCP/IP
2026-11-30T12:00:00.500000Z\t   13 Query\tSELECT 1 /*!50000 UNION SELECT 2 */
";
        let scan = run(log, Format::MySqlGeneral, Engine::MySql, &["10.0.0.1"]);
        assert_eq!(rules(&scan), vec!["CONEXION_DIRECTA", "TAUTOLOGIA_OR", "FUNCION_PELIGROSA", "SQL_INVALIDO"]);
        assert_eq!(scan.findings[3].origin, "10.0.0.1");
        assert_eq!(scan.statements, 4);
    }

    #[test]
    fn mariadb_audit_log() {
        let log = "\
20261130 12:00:00,db-host,app,10.0.0.8,30,0,CONNECT,ventas,,0
20261130 12:00:01,db-host,app,10.0.0.8,30,101,QUERY,ventas,'SELECT * FROM clientes WHERE nombre = \\'\\' OR \\'1\\'=\\'1\\'',0
20261130 12:00:02,db-host,app,10.0.0.8,30,102,QUERY,ventas,'SELECT nombre, saldo FROM clientes WHERE id = 2',0
20261130 12:00:03,db-host,rdsadmin,localhost,31,103,QUERY,mysql,'DELETE FROM mysql.rds_heartbeat2',0
";
        let scan = run(log, Format::MySqlAudit, Engine::MariaDb, &["10.0.0.1"]);
        assert_eq!(rules(&scan), vec!["CONEXION_DIRECTA", "TAUTOLOGIA_OR"]);
    }

    #[test]
    fn repeated_findings_are_grouped() {
        let line = "2026-11-30 12:00:00 UTC:10.0.0.9(1):app@ventas:[5]:LOG:  statement: SELECT 1 UNION SELECT 2\n";
        let scan = run(&line.repeat(50), Format::Postgres, Engine::Postgres, &[]);
        assert_eq!(scan.findings.len(), 1);
        assert_eq!(scan.repeated, 49);
    }
}
