//! Caché de decisiones. Guarda **solo la decisión** ("permitida" o "regla X") bajo una
//! huella de 128 bits del texto, nunca el SQL ni datos de la aplicación.
//!
//! - La huella son dos SipHash con claves aleatorias del proceso: nadie puede fabricar desde
//!   fuera dos consultas con la misma huella para colar un ataque como "permitida".
//! - El comentario de contexto del SDK (`/* dbshield: usuario=... */`) al inicio no forma
//!   parte de la huella. Si no, cada usuario tendría su propia entrada. Solo se omite si es
//!   un comentario simple (sin `/*` dentro), que todos los motores ignoran igual.
//! - No se guardan las consultas `SET dbshield.*`, porque llevan datos declarados por la
//!   aplicación.
//! - Tamaño acotado en dos generaciones: cuando la actual se llena pasa a ser la anterior,
//!   y la anterior se descarta. Lo usado hace poco sobrevive; un ataque con miles de
//!   consultas distintas solo vacía la caché, no hace crecer la memoria.

use crate::{inspect, Engine, Inspection, Rule};
use std::collections::hash_map::RandomState;
use std::collections::HashMap;
use std::hash::BuildHasher;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;

const SHARDS: usize = 16;

pub struct DecisionCache {
    shards: Vec<Mutex<Generations>>,
    per_generation: usize,
    keys: (RandomState, RandomState),
    hits: AtomicU64,
    misses: AtomicU64,
}

#[derive(Default)]
struct Generations {
    current: HashMap<u128, Option<Rule>>,
    previous: HashMap<u128, Option<Rule>>,
}

/// Contadores para métricas.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct CacheStats {
    pub hits: u64,
    pub misses: u64,
    pub entries: u64,
}

impl DecisionCache {
    /// `capacity` es el máximo aproximado de decisiones guardadas; 0 desactiva la caché.
    pub fn new(capacity: usize) -> Self {
        DecisionCache {
            shards: (0..SHARDS).map(|_| Mutex::new(Generations::default())).collect(),
            per_generation: capacity / SHARDS / 2,
            keys: (RandomState::new(), RandomState::new()),
            hits: AtomicU64::new(0),
            misses: AtomicU64::new(0),
        }
    }

    /// Igual que [`crate::inspect`], pero reutiliza la decisión si ya vio esa consulta.
    pub fn inspect(&self, sql: &str, engine: Engine) -> Inspection {
        if self.per_generation == 0 || sql.len() > crate::MAX_SQL_BYTES {
            return inspect(sql, engine);
        }
        let key = self.key(without_context_comment(sql), engine);
        let shard = &self.shards[(key as usize) % SHARDS];
        if let Some(rule) = lock(shard).get(key) {
            self.hits.fetch_add(1, Ordering::Relaxed);
            return Inspection { rule, ..Default::default() };
        }
        self.misses.fetch_add(1, Ordering::Relaxed);
        let inspection = inspect(sql, engine);
        if inspection.settings.is_empty() {
            lock(shard).insert(key, inspection.rule, self.per_generation);
        }
        inspection
    }

    pub fn stats(&self) -> CacheStats {
        CacheStats {
            hits: self.hits.load(Ordering::Relaxed),
            misses: self.misses.load(Ordering::Relaxed),
            entries: self.shards.iter().map(|s| lock(s).len() as u64).sum(),
        }
    }

    fn key(&self, text: &str, engine: Engine) -> u128 {
        let hash = |state: &RandomState| state.hash_one((engine as u8, text));
        (u128::from(hash(&self.keys.0)) << 64) | u128::from(hash(&self.keys.1))
    }
}

impl Generations {
    fn get(&mut self, key: u128) -> Option<Option<Rule>> {
        if let Some(rule) = self.current.get(&key) {
            return Some(*rule);
        }
        let rule = self.previous.remove(&key)?;
        self.current.insert(key, rule);
        Some(rule)
    }

    fn insert(&mut self, key: u128, rule: Option<Rule>, per_generation: usize) {
        if self.current.len() >= per_generation {
            self.previous = std::mem::take(&mut self.current);
        }
        self.current.insert(key, rule);
    }

    fn len(&self) -> usize {
        self.current.len() + self.previous.len()
    }
}

fn lock(shard: &Mutex<Generations>) -> std::sync::MutexGuard<'_, Generations> {
    shard.lock().unwrap_or_else(|e| e.into_inner())
}

/// Quita un `/* dbshield: ... */` inicial (sin comentarios anidados dentro).
fn without_context_comment(sql: &str) -> &str {
    let trimmed = sql.trim_start();
    let Some(body) = trimmed.strip_prefix("/*") else { return sql };
    if !body.trim_start().starts_with("dbshield:") {
        return sql;
    }
    match body.find("*/") {
        Some(end) if !body[..end].contains("/*") => &body[end + 2..],
        _ => sql,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn caches_decisions_not_text() {
        let cache = DecisionCache::new(1000);
        let attack = "SELECT * FROM t WHERE a = 0 OR 1=1";
        assert_eq!(cache.inspect(attack, Engine::Postgres).rule, Some(Rule::TautologiaOr));
        assert_eq!(cache.inspect(attack, Engine::Postgres).rule, Some(Rule::TautologiaOr));
        assert_eq!(cache.inspect("SELECT 1", Engine::Postgres).rule, None);
        assert_eq!(cache.inspect("SELECT 1", Engine::Postgres).rule, None);
        assert_eq!(cache.stats(), CacheStats { hits: 2, misses: 2, entries: 2 });
    }

    #[test]
    fn context_comment_shares_the_entry() {
        let cache = DecisionCache::new(1000);
        cache.inspect("/* dbshield: usuario='ana' */ SELECT a FROM t WHERE id = $1", Engine::Postgres);
        cache.inspect("/* dbshield: usuario='luis', ip='1.2.3.4' */ SELECT a FROM t WHERE id = $1", Engine::Postgres);
        assert_eq!(cache.stats().hits, 1);
        // Un comentario con otro comentario dentro no se quita: se decide sobre todo el texto.
        let nested = "/* dbshield: x /* y */ SELECT 1 */ SELECT 2 UNION SELECT 3";
        assert_eq!(without_context_comment(nested), nested);
        assert_eq!(cache.inspect(nested, Engine::Postgres).rule, inspect(nested, Engine::Postgres).rule);
        // Comentarios normales tampoco se quitan.
        assert_eq!(without_context_comment("/* hola */ SELECT 1"), "/* hola */ SELECT 1");
    }

    #[test]
    fn engine_is_part_of_the_key() {
        let cache = DecisionCache::new(1000);
        assert_eq!(cache.inspect("SELECT SLEEP(1)", Engine::Postgres).rule, None);
        assert_eq!(cache.inspect("SELECT SLEEP(1)", Engine::MySql).rule, Some(Rule::FuncionPeligrosa));
    }

    #[test]
    fn settings_are_not_cached() {
        let cache = DecisionCache::new(1000);
        let sql = "SET dbshield.usuario_app = 'maria@empresa.com'";
        assert_eq!(cache.inspect(sql, Engine::Postgres).settings.app_user.as_deref(), Some("maria@empresa.com"));
        assert_eq!(cache.inspect(sql, Engine::Postgres).settings.app_user.as_deref(), Some("maria@empresa.com"));
        assert_eq!(cache.stats().entries, 0);
    }

    #[test]
    fn size_is_bounded_and_disabled_with_zero() {
        let cache = DecisionCache::new(320);
        for i in 0..5000 {
            cache.inspect(&format!("SELECT {i}"), Engine::Postgres);
        }
        assert!(cache.stats().entries <= 320, "{:?}", cache.stats());
        let off = DecisionCache::new(0);
        off.inspect("SELECT 1", Engine::Postgres);
        off.inspect("SELECT 1", Engine::Postgres);
        assert_eq!(off.stats(), CacheStats::default());
    }

    #[test]
    fn same_decisions_as_without_cache() {
        let cache = DecisionCache::new(1000);
        let queries = [
            "SELECT 1", "DELETE FROM t", "SELECT 1 UNION SELECT 2", "SELECT pg_sleep(1)",
            "/* dbshield: usuario='a' */ SELECT * FROM t WHERE a=1 OR 1=1", "SELEC", "SET role = admin",
        ];
        for _ in 0..3 {
            for q in queries {
                assert_eq!(cache.inspect(q, Engine::Postgres).rule, inspect(q, Engine::Postgres).rule, "{q}");
            }
        }
    }
}
