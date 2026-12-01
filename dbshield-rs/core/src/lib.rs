//! # dbshield-core
//!
//! Núcleo de reglas de DB-Shield 2.0. Las reglas se escriben **una sola vez** y se
//! evalúan sobre [`Fact`]s, una descripción neutral de la consulta. Cada motor solo
//! aporta su traductor (analizador SQL → hechos) y su [`Profile`] (qué funciones son
//! peligrosas, qué esquemas son de sistema, qué variables de sesión son sensibles).
//!
//! ```text
//! SQL ─► analizador del motor ─► hechos comunes ─► 10 reglas ─► decisión
//! ```
//!
//! El núcleo nunca guarda ni devuelve el texto SQL: solo la regla incumplida y el
//! contexto de aplicación que la propia aplicación declaró (usuario, IP, ruta).

mod cache;
mod context;
mod facts;
mod rules;

#[cfg(any(feature = "mysql", feature = "sqlite"))]
mod mysql;
#[cfg(feature = "postgres")]
mod postgres;

pub use cache::{CacheStats, DecisionCache};
pub use context::{context_from_comment, AppContext};
pub use facts::{compare, Const, Fact, StatementKind, WriteKind};
pub use rules::{evaluate, Profile, Rule};

/// Límite de tamaño de una consulta, igual que el proxy Python (64 KiB).
pub const MAX_SQL_BYTES: usize = 65_536;

/// Motores soportados por el núcleo.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Engine {
    Postgres,
    MySql,
    MariaDb,
    /// Solo desde el SDK: SQLite no tiene red, así que no hay agente delante.
    Sqlite,
}

impl Engine {
    pub fn name(self) -> &'static str {
        match self {
            Engine::Postgres => "postgresql",
            Engine::MySql => "mysql",
            Engine::MariaDb => "mariadb",
            Engine::Sqlite => "sqlite",
        }
    }

    pub fn profile(self) -> &'static Profile {
        match self {
            Engine::Postgres => &rules::POSTGRES,
            Engine::MySql | Engine::MariaDb => &rules::MYSQL,
            Engine::Sqlite => &rules::SQLITE,
        }
    }
}

/// Resultado de inspeccionar una consulta.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Inspection {
    /// Regla incumplida; `None` significa que la consulta está permitida.
    pub rule: Option<Rule>,
    /// Contexto declarado por la aplicación con `SET dbshield.*` en esta consulta.
    pub settings: AppContext,
}

impl Inspection {
    pub fn blocked(&self) -> bool {
        self.rule.is_some()
    }
}

/// Inspecciona `sql` para `engine` y devuelve la primera regla incumplida.
pub fn inspect(sql: &str, engine: Engine) -> Inspection {
    if sql.len() > MAX_SQL_BYTES {
        return Inspection { rule: Some(Rule::ConsultaDemasiadoGrande), ..Default::default() };
    }
    match extract_facts(sql, engine) {
        Ok(facts) => inspect_facts(&facts, engine),
        Err(()) => Inspection { rule: Some(Rule::SqlInvalido), ..Default::default() },
    }
}

/// Decide a partir de hechos ya extraídos. Lo usa la extensión de PostgreSQL, que obtiene
/// los hechos con el analizador del propio servidor en lugar de libpg_query.
pub fn inspect_facts(facts: &[Fact], engine: Engine) -> Inspection {
    let profile = engine.profile();
    let mut settings = AppContext::default();
    for fact in facts {
        if let Some(rule) = evaluate(fact, profile) {
            return Inspection { rule: Some(rule), settings: AppContext::default() };
        }
        if let Fact::SetVariable { name, raw: Some(value), .. } = fact {
            settings.apply_setting(name, value);
        }
    }
    Inspection { rule: None, settings }
}

/// Atajo compatible con `policy.inspect_sql` del proxy Python.
pub fn inspect_sql(sql: &str) -> Option<&'static str> {
    inspect(sql, Engine::Postgres).rule.map(Rule::code)
}

#[allow(unused_variables)] // sin motores habilitados no se usa `sql`
fn extract_facts(sql: &str, engine: Engine) -> Result<Vec<Fact>, ()> {
    match engine {
        #[cfg(feature = "postgres")]
        Engine::Postgres => postgres::facts(sql),
        #[cfg(feature = "mysql")]
        Engine::MySql | Engine::MariaDb => mysql::facts(sql),
        #[cfg(feature = "sqlite")]
        Engine::Sqlite => mysql::facts_sqlite(sql),
        #[allow(unreachable_patterns)]
        _ => Err(()),
    }
}
