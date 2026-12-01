//! ¿Este valor es un ataque guardado en la base? Lo usa el trigger de cuarentena.
//!
//! - **XSS**: marcadores de script en HTML (`<script`, `javascript:`, `onerror=`...).
//! - **Inyección SQL**: se coloca el valor donde lo pondría una aplicación vulnerable
//!   (`WHERE c = '<valor>'` y `WHERE c = <valor>`) y se revisa con las mismas reglas del
//!   núcleo. `' OR '1'='1` produce una tautología; `x'; DROP TABLE t; --` produce una
//!   segunda sentencia prohibida. Un texto normal (incluido `O'Brien`) no forma SQL válido
//!   o no incumple ninguna regla, así que no se retiene.

use crate::facts::facts_from_sql;
use dbshield_core::{inspect_facts, Engine, Rule};

/// Solo se revisan los primeros 4 KiB de cada valor.
const MAX_CHECK: usize = 4096;

const XSS_MARKERS: &[&str] = &[
    "<script", "javascript:", "vbscript:", "onerror=", "onload=", "onmouseover=", "onfocus=",
    "<iframe", "<object", "<embed", "srcdoc=", "document.cookie",
];

const SQL_WORDS: &[&str] = &[
    "or", "and", "union", "select", "sleep", "drop", "delete", "insert", "update", "exec", "into",
    "pg_", "benchmark", "waitfor", "truncate", "alter", "copy",
];

pub fn reason(value: &str) -> Option<String> {
    let value = truncate(value, MAX_CHECK);
    let lower = value.to_lowercase();
    let compact: String = lower.chars().filter(|c| !c.is_whitespace()).collect();
    if XSS_MARKERS.iter().any(|m| compact.contains(m)) {
        return Some("XSS".into());
    }
    if !looks_like_sql(value, &lower) {
        return None;
    }
    for template in ["SELECT 1 FROM t WHERE c = '{}'", "SELECT 1 FROM t WHERE c = {}"] {
        let sql = template.replace("{}", value);
        let Ok(facts) = facts_from_sql(&sql) else { continue };
        match inspect_facts(&facts, Engine::Postgres).rule {
            Some(Rule::SqlInvalido) | None => {}
            Some(rule) => return Some(format!("INYECCION_SQL:{}", rule.code())),
        }
    }
    None
}

/// Filtro rápido: sin comillas, punto y coma, comentarios ni palabras SQL no hay nada que analizar.
fn looks_like_sql(value: &str, lower: &str) -> bool {
    if value.contains('\'') || value.contains(';') || value.contains("--") || value.contains("/*") {
        return true;
    }
    lower
        .split(|c: char| !(c.is_ascii_alphanumeric() || c == '_'))
        .any(|word| SQL_WORDS.iter().any(|w| word == *w || (w.ends_with('_') && word.starts_with(w))))
}

fn truncate(value: &str, max: usize) -> &str {
    if value.len() <= max {
        return value;
    }
    let mut end = max;
    while !value.is_char_boundary(end) {
        end -= 1;
    }
    &value[..end]
}
