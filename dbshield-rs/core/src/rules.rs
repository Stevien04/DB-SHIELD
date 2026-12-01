//! Las 10 reglas de DB-Shield, escritas una sola vez para todos los motores.

use crate::facts::{Fact, StatementKind, WriteKind};

/// Regla incumplida. `code()` es el identificador que guardan la auditoría,
/// Prometheus, Telegram y Jira (el mismo que usaba el proxy Python).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Rule {
    ConsultaDemasiadoGrande,
    SqlInvalido,
    OperacionNoPermitida,
    EscrituraSinFiltro,
    EscrituraCatalogoNoPermitida,
    CreacionNoPermitida,
    UnionNoPermitido,
    TautologiaOr,
    FuncionPeligrosa,
    CambioSeguridadNoPermitido,
}

impl Rule {
    pub const ALL: [Rule; 10] = [
        Rule::ConsultaDemasiadoGrande,
        Rule::SqlInvalido,
        Rule::OperacionNoPermitida,
        Rule::EscrituraSinFiltro,
        Rule::EscrituraCatalogoNoPermitida,
        Rule::CreacionNoPermitida,
        Rule::UnionNoPermitido,
        Rule::TautologiaOr,
        Rule::FuncionPeligrosa,
        Rule::CambioSeguridadNoPermitido,
    ];

    pub fn code(self) -> &'static str {
        match self {
            Rule::ConsultaDemasiadoGrande => "CONSULTA_DEMASIADO_GRANDE",
            Rule::SqlInvalido => "SQL_INVALIDO",
            Rule::OperacionNoPermitida => "OPERACION_NO_PERMITIDA",
            Rule::EscrituraSinFiltro => "ESCRITURA_SIN_FILTRO",
            Rule::EscrituraCatalogoNoPermitida => "ESCRITURA_CATALOGO_NO_PERMITIDA",
            Rule::CreacionNoPermitida => "CREACION_NO_PERMITIDA",
            Rule::UnionNoPermitido => "UNION_NO_PERMITIDO",
            Rule::TautologiaOr => "TAUTOLOGIA_OR",
            Rule::FuncionPeligrosa => "FUNCION_PELIGROSA",
            Rule::CambioSeguridadNoPermitido => "CAMBIO_SEGURIDAD_NO_PERMITIDO",
        }
    }
}

impl std::fmt::Display for Rule {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(self.code())
    }
}

/// Lo que cambia de un motor a otro. Las reglas no cambian.
#[derive(Debug)]
pub struct Profile {
    pub allowed_statements: &'static [StatementKind],
    pub dangerous_functions: &'static [&'static str],
    pub catalog_schemas: &'static [&'static str],
    /// Prefijo de tablas de sistema (`pg_` en PostgreSQL).
    pub catalog_table_prefix: Option<&'static str>,
    /// Variables de sesión que no se pueden cambiar...
    pub security_settings: &'static [&'static str],
    /// ...salvo a estos valores (los que repiten libpq, HeidiSQL o el conector MySQL al iniciar).
    pub safe_setting_values: &'static [(&'static str, &'static [&'static str])],
}

const COMMON_STATEMENTS: &[StatementKind] = &[
    StatementKind::Select,
    StatementKind::Insert,
    StatementKind::Update,
    StatementKind::Delete,
    StatementKind::Transaction,
    StatementKind::Set,
    StatementKind::Show,
    StatementKind::Explain,
    StatementKind::Discard,
    StatementKind::Deallocate,
];

pub static POSTGRES: Profile = Profile {
    allowed_statements: COMMON_STATEMENTS,
    dangerous_functions: &[
        "pg_sleep", "pg_sleep_for", "pg_sleep_until", "pg_read_file", "pg_read_binary_file",
        "pg_ls_dir", "lo_import", "lo_export", "dblink", "dblink_exec", "pg_terminate_backend",
        "pg_cancel_backend", "set_config", "query_to_xml", "database_to_xml", "schema_to_xml",
    ],
    catalog_schemas: &["pg_catalog", "information_schema"],
    catalog_table_prefix: Some("pg_"),
    security_settings: &[
        "client_encoding", "standard_conforming_strings", "backslash_quote", "role",
        "session_authorization",
    ],
    safe_setting_values: &[
        ("client_encoding", &["UTF8", "UNICODE"]),
        ("standard_conforming_strings", &["ON", "TRUE", "1"]),
    ],
};

pub static MYSQL: Profile = Profile {
    allowed_statements: COMMON_STATEMENTS,
    dangerous_functions: &[
        "sleep", "benchmark", "load_file", "sys_exec", "sys_eval", "get_lock",
        "release_all_locks", "master_pos_wait", "source_pos_wait", "extractvalue", "updatexml",
    ],
    catalog_schemas: &["mysql", "information_schema", "performance_schema", "sys"],
    catalog_table_prefix: None,
    security_settings: &[
        "names", "character_set_client", "character_set_connection", "sql_mode", "sql_log_bin",
        "sql_safe_updates", "role", "secure_file_priv", "general_log", "general_log_file",
    ],
    safe_setting_values: &[
        ("names", &["UTF8MB4", "UTF8", "UTF8MB3"]),
        ("character_set_client", &["UTF8MB4", "UTF8", "UTF8MB3"]),
        ("character_set_connection", &["UTF8MB4", "UTF8", "UTF8MB3"]),
    ],
};

pub static SQLITE: Profile = Profile {
    allowed_statements: COMMON_STATEMENTS,
    dangerous_functions: &[
        // Cargar código nativo, leer/escribir archivos (shell y extensiones comunes) y
        // los generadores de blobs gigantes que se usan para retrasos ciegos.
        "load_extension", "readfile", "writefile", "edit", "fts3_tokenizer", "randomblob",
        "zeroblob",
    ],
    catalog_schemas: &[],
    catalog_table_prefix: Some("sqlite_"),
    // SQLite no tiene SET: su configuración es PRAGMA, que no está permitido.
    security_settings: &[],
    safe_setting_values: &[],
};

/// Aplica las reglas a un hecho. Devuelve la primera regla incumplida.
pub fn evaluate(fact: &Fact, profile: &Profile) -> Option<Rule> {
    match fact {
        Fact::Statement(kind) => {
            (!profile.allowed_statements.contains(kind)).then_some(Rule::OperacionNoPermitida)
        }
        Fact::Write { kind, has_filter, schema, table } => {
            if *kind != WriteKind::Insert && !has_filter {
                return Some(Rule::EscrituraSinFiltro);
            }
            let schema = schema.to_lowercase();
            let table = table.to_lowercase();
            let system_schema = profile.catalog_schemas.contains(&schema.as_str());
            let system_table = profile.catalog_table_prefix.is_some_and(|p| table.starts_with(p));
            (system_schema || system_table).then_some(Rule::EscrituraCatalogoNoPermitida)
        }
        Fact::SelectInto => Some(Rule::CreacionNoPermitida),
        Fact::Union => Some(Rule::UnionNoPermitido),
        Fact::OrBranchAlwaysTrue => Some(Rule::TautologiaOr),
        Fact::FunctionCall(name) => {
            profile.dangerous_functions.contains(&name.as_str()).then_some(Rule::FuncionPeligrosa)
        }
        Fact::SetVariable { name, value, .. } => {
            let name = name.to_lowercase();
            if !profile.security_settings.contains(&name.as_str()) {
                return None;
            }
            let safe = profile.safe_setting_values.iter().any(|(setting, values)| {
                *setting == name && value.as_deref().is_some_and(|v| values.contains(&v))
            });
            (!safe).then_some(Rule::CambioSeguridadNoPermitido)
        }
    }
}
