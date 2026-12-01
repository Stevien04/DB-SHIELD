//! Interfaz C del núcleo DB-Shield. Es lo único que ven los SDK: una función que recibe
//! los bytes UTF-8 de una consulta y devuelve un número. No reserva memoria que el
//! llamador deba liberar, no guarda estado y no conserva el SQL.
//!
//! ```c
//! int32_t dbshield_inspect(const uint8_t *sql, int64_t len, int32_t engine);
//! const char *dbshield_rule_code(int32_t result);   // "TAUTOLOGIA_OR", ... o NULL
//! const char *dbshield_version(void);
//! void dbshield_cache_stats(uint64_t out[3]);       // aciertos, fallos, entradas
//! ```
//!
//! Las decisiones se recuerdan en una caché del proceso (10000 por defecto, o lo que diga
//! la variable `DBSHIELD_DECISION_CACHE_SIZE`; 0 la desactiva). Guarda solo la decisión.
//!
//! Motores: 0 PostgreSQL, 1 MySQL, 2 MariaDB, 3 SQLite.
//! Resultado: 0 permitida, 1..=10 regla incumplida (orden de `Rule::ALL`), -1 motor desconocido.

use dbshield_core::{DecisionCache, Engine, Rule, MAX_SQL_BYTES};
use std::ffi::c_char;
use std::panic::catch_unwind;
use std::sync::OnceLock;

fn cache() -> &'static DecisionCache {
    static CACHE: OnceLock<DecisionCache> = OnceLock::new();
    CACHE.get_or_init(|| {
        let size = std::env::var("DBSHIELD_DECISION_CACHE_SIZE").ok().and_then(|v| v.parse().ok());
        DecisionCache::new(size.unwrap_or(10_000))
    })
}

const RULE_CODES: [&[u8]; 10] = [
    b"CONSULTA_DEMASIADO_GRANDE\0",
    b"SQL_INVALIDO\0",
    b"OPERACION_NO_PERMITIDA\0",
    b"ESCRITURA_SIN_FILTRO\0",
    b"ESCRITURA_CATALOGO_NO_PERMITIDA\0",
    b"CREACION_NO_PERMITIDA\0",
    b"UNION_NO_PERMITIDO\0",
    b"TAUTOLOGIA_OR\0",
    b"FUNCION_PELIGROSA\0",
    b"CAMBIO_SEGURIDAD_NO_PERMITIDO\0",
];

fn result_of(rule: Rule) -> i32 {
    Rule::ALL.iter().position(|r| *r == rule).map_or(2, |i| i as i32 + 1)
}

/// Inspecciona una consulta. Ante cualquier fallo interno decide "bloquear" (SQL_INVALIDO).
///
/// # Safety
/// `sql` debe apuntar a `len` bytes legibles (puede ser nulo si `len` es 0).
#[no_mangle]
pub unsafe extern "C" fn dbshield_inspect(sql: *const u8, len: i64, engine: i32) -> i32 {
    let engine = match engine {
        0 => Engine::Postgres,
        1 => Engine::MySql,
        2 => Engine::MariaDb,
        3 => Engine::Sqlite,
        _ => return -1,
    };
    if len < 0 || (sql.is_null() && len != 0) {
        return result_of(Rule::SqlInvalido);
    }
    if len as u64 > MAX_SQL_BYTES as u64 {
        return result_of(Rule::ConsultaDemasiadoGrande);
    }
    let bytes = if len == 0 { &[][..] } else { std::slice::from_raw_parts(sql, len as usize) };
    let Ok(text) = std::str::from_utf8(bytes) else { return result_of(Rule::SqlInvalido) };
    catch_unwind(|| cache().inspect(text, engine).rule)
        .map(|rule| rule.map_or(0, result_of))
        .unwrap_or_else(|_| result_of(Rule::SqlInvalido))
}

/// Código de la regla para un resultado de `dbshield_inspect` (NULL si es 0 o inválido).
/// La cadena es estática: no se libera.
#[no_mangle]
pub extern "C" fn dbshield_rule_code(result: i32) -> *const c_char {
    match usize::try_from(result).ok().and_then(|r| r.checked_sub(1)).and_then(|i| RULE_CODES.get(i)) {
        Some(code) => code.as_ptr().cast(),
        None => std::ptr::null(),
    }
}

/// Aciertos, fallos y entradas de la caché de decisiones.
///
/// # Safety
/// `out` debe apuntar a 3 enteros de 64 bits escribibles.
#[no_mangle]
pub unsafe extern "C" fn dbshield_cache_stats(out: *mut u64) {
    if out.is_null() {
        return;
    }
    let stats = cache().stats();
    *out = stats.hits;
    *out.add(1) = stats.misses;
    *out.add(2) = stats.entries;
}

/// Versión del núcleo (cadena estática).
#[no_mangle]
pub extern "C" fn dbshield_version() -> *const c_char {
    concat!(env!("CARGO_PKG_VERSION"), "\0").as_ptr().cast()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::ffi::CStr;

    fn run(sql: &str, engine: i32) -> Option<String> {
        let result = unsafe { dbshield_inspect(sql.as_ptr(), sql.len() as i64, engine) };
        let code = dbshield_rule_code(result);
        (!code.is_null()).then(|| unsafe { CStr::from_ptr(code) }.to_str().unwrap().to_string())
    }

    #[test]
    fn codes_match_core() {
        for (i, rule) in Rule::ALL.iter().enumerate() {
            let code = unsafe { CStr::from_ptr(dbshield_rule_code(i as i32 + 1)) };
            assert_eq!(code.to_str().unwrap(), rule.code());
        }
        assert!(dbshield_rule_code(0).is_null());
        assert!(dbshield_rule_code(11).is_null());
    }

    #[test]
    fn inspects_each_engine() {
        assert_eq!(run("SELECT 1", 0), None);
        assert_eq!(run("SELECT * FROM t WHERE a = 0 OR 1=1", 0).as_deref(), Some("TAUTOLOGIA_OR"));
        assert_eq!(run("SELECT SLEEP(5)", 1).as_deref(), Some("FUNCION_PELIGROSA"));
        assert_eq!(run("SELECT 1 /*M!100100 UNION SELECT 2 */", 2).as_deref(), Some("SQL_INVALIDO"));
        assert_eq!(run("PRAGMA writable_schema = 1", 3).as_deref(), Some("OPERACION_NO_PERMITIDA"));
        assert_eq!(unsafe { dbshield_inspect(b"SELECT 1".as_ptr(), 8, 9) }, -1);
        assert_eq!(unsafe { dbshield_inspect(std::ptr::null(), 5, 0) }, 2);
        assert_eq!(unsafe { dbshield_inspect([0xffu8, 0xfe].as_ptr(), 2, 0) }, 2);
        assert_eq!(run(&"x".repeat(MAX_SQL_BYTES + 1), 0).as_deref(), Some("CONSULTA_DEMASIADO_GRANDE"));
    }

    #[test]
    fn repeated_queries_hit_the_cache() {
        let mut before = [0u64; 3];
        unsafe { dbshield_cache_stats(before.as_mut_ptr()) };
        assert_eq!(run("SELECT nombre FROM clientes_cache WHERE id = $1", 0), None);
        assert_eq!(run("SELECT nombre FROM clientes_cache WHERE id = $1", 0), None);
        let mut after = [0u64; 3];
        unsafe { dbshield_cache_stats(after.as_mut_ptr()) };
        assert!(after[0] > before[0]);
    }
}
