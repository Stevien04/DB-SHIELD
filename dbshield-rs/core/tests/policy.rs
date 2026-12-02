//! Casos de `sql-proxy/test_policy.py` portados, más los de MySQL/MariaDB y contexto.

use dbshield_core::{context_from_comment, inspect, inspect_sql, Engine, Rule};

fn pg(sql: &str) -> Option<&'static str> {
    inspect_sql(sql)
}

fn my(sql: &str) -> Option<&'static str> {
    inspect(sql, Engine::MySql).rule.map(Rule::code)
}

// ---------- PostgreSQL: mismos casos que test_policy.py ----------

#[test]
fn pg_client_startup_settings() {
    for sql in [
        "SET client_encoding TO 'UTF8'",
        "SET client_encoding TO \"UTF8\"",
        "SET NAMES 'UTF8'",
        "SET standard_conforming_strings TO on",
    ] {
        assert_eq!(pg(sql), None, "{sql}");
    }
    for sql in [
        "SET client_encoding TO 'SQL_ASCII'",
        "SET client_encoding TO 'WIN1252'",
        "SET standard_conforming_strings TO off",
        "RESET client_encoding",
        "SET ROLE admin",
    ] {
        assert_eq!(pg(sql), Some("CAMBIO_SEGURIDAD_NO_PERMITIDO"), "{sql}");
    }
}

#[test]
fn pg_legitimate_business_queries() {
    for sql in [
        "SELECT * FROM productos WHERE id = $1",
        "INSERT INTO pedidos(id, total) VALUES($1, $2)",
        "UPDATE productos SET stock = stock - 1 WHERE id = $1",
        "DELETE FROM carrito WHERE usuario = $1",
        "SELECT 'OR 1=1; DROP TABLE pedidos' AS texto",
        "SELECT * FROM productos WHERE 1=1 AND stock > 0",
        "BEGIN; SELECT count(*) FROM productos; COMMIT;",
        "SELECT * FROM productos WHERE id = 1 OR id = 2",
    ] {
        assert_eq!(pg(sql), None, "{sql}");
    }
}

#[test]
fn pg_attack_variations() {
    for sql in [
        "SELECT * FROM usuarios WHERE nombre = '' OR 1=1",
        "SELECT * FROM usuarios WHERE id=0 OR 'x'='x'",
        "SELECT * FROM usuarios WHERE id=0 oR/**/2>1",
        "SELECT * FROM usuarios WHERE id=0 OR true",
        "SELECT * FROM usuarios WHERE id=0 OR NOT false",
        "SELECT 1 UNION SELECT 2",
        "SELECT pg_catalog.pg_sleep(5)",
        "SELECT pg_read_file('/etc/passwd')",
        "COPY usuarios TO PROGRAM 'id'",
        "DO $$BEGIN NULL; END$$",
        "SELECT 1; DROP TABLE pedidos",
        "SET client_encoding = 'SQL_ASCII'",
        "EXECUTE hidden_attack",
        "DELETE FROM pedidos",
        "WITH x AS (DELETE FROM pedidos RETURNING *) SELECT * FROM x",
        "WITH x AS (UPDATE pg_catalog.pg_authid SET rolsuper=true WHERE oid=1 RETURNING *) SELECT * FROM x",
    ] {
        assert!(pg(sql).is_some(), "no bloqueó: {sql}");
    }
}

#[test]
fn pg_each_rule_has_its_code() {
    let cases = [
        ("SELECT 1 FROM t WHERE id = 0 OR 1=1", "TAUTOLOGIA_OR"),
        ("SELECT 1 UNION SELECT 2", "UNION_NO_PERMITIDO"),
        ("SELECT pg_sleep(1)", "FUNCION_PELIGROSA"),
        ("DROP TABLE pedidos", "OPERACION_NO_PERMITIDA"),
        ("DELETE FROM pedidos", "ESCRITURA_SIN_FILTRO"),
        ("UPDATE pg_authid SET rolsuper = true WHERE oid = 1", "ESCRITURA_CATALOGO_NO_PERMITIDA"),
        ("SELECT * INTO copia FROM pedidos", "CREACION_NO_PERMITIDA"),
        ("SET ROLE postgres", "CAMBIO_SEGURIDAD_NO_PERMITIDO"),
        ("SELEC * FORM x", "SQL_INVALIDO"),
    ];
    for (sql, code) in cases {
        assert_eq!(pg(sql), Some(code), "{sql}");
    }
    let huge = format!("SELECT '{}'", "a".repeat(70_000));
    assert_eq!(pg(&huge), Some("CONSULTA_DEMASIADO_GRANDE"));
}

#[test]
fn pg_app_context_settings_are_allowed_and_captured() {
    let result = inspect("SET dbshield.usuario_app = 'maria@empresa.com'", Engine::Postgres);
    assert!(!result.blocked());
    assert_eq!(result.settings.app_user.as_deref(), Some("maria@empresa.com"));

    let result = inspect("SET dbshield.ip_cliente = '190.45.10.20'", Engine::Postgres);
    assert_eq!(result.settings.client_ip.as_deref(), Some("190.45.10.20"));

    // Una IP falsa no se acepta como IP.
    let result = inspect("SET dbshield.ip_cliente = 'no-es-ip'", Engine::Postgres);
    assert_eq!(result.settings.client_ip, None);
}

// ---------- MySQL / MariaDB: las mismas reglas con otro analizador ----------

#[test]
fn mysql_legitimate_queries() {
    for sql in [
        "SELECT * FROM productos WHERE id = ?",
        "INSERT INTO pedidos(id, total) VALUES(?, ?)",
        "UPDATE productos SET stock = stock - 1 WHERE id = ?",
        "DELETE FROM carrito WHERE usuario = ?",
        "SELECT 'OR 1=1; DROP TABLE pedidos' AS texto",
        "SELECT * FROM productos WHERE 1=1 AND stock > 0",
        "START TRANSACTION; SELECT COUNT(*) FROM productos; COMMIT",
        "SELECT * FROM productos WHERE id = 1 OR id = 2",
        "SET NAMES utf8mb4",
        "SET autocommit = 1",
        "SHOW TABLES",
        "SET @dbshield_usuario_app = 'maria@empresa.com'",
        // Literales con comillas escapadas (antes daban SQL_INVALIDO).
        "SELECT 'O''Brien' AS apellido",
        "SELECT 'O\\'Brien' AS apellido",
        "SELECT 'O''Brien; calle 5 -- piso 2' AS dato",
        "INSERT INTO clientes(nombre) VALUES ('D''Angelo'), ('l\\'Oreal')",
        "SELECT 'a||b' AS texto, \"x||y\" AS otro",
        // Así llega el Execute de una sentencia preparada cuyo VALOR es un ataque: es un dato
        // (antes daba TAUTOLOGIA_OR).
        "SELECT name FROM u WHERE name = 'x\\' OR \\'1\\'=\\'1'",
        "SELECT name FROM u WHERE name = 'x'' OR ''1''=''1'",
    ] {
        assert_eq!(my(sql), None, "{sql}");
    }
}

#[test]
fn mysql_pipes_as_or_keeps_working() {
    for sql in [
        "SELECT * FROM t WHERE id=0 || 1=1",
        "SELECT * FROM t WHERE nombre = 'O''Brien' || 1=1",
        "SELECT * FROM t\r\nWHERE nombre = 'ñandú'\r\n  || 'a'='a'",
        "SELECT * FROM t WHERE a='x||y' || 2>1",
    ] {
        assert_eq!(my(sql), Some("TAUTOLOGIA_OR"), "{sql}");
    }
}

#[test]
fn mysql_attack_variations() {
    let cases = [
        ("SELECT * FROM usuarios WHERE nombre = '' OR 1=1", "TAUTOLOGIA_OR"),
        ("SELECT * FROM usuarios WHERE id=0 OR 'x'='x'", "TAUTOLOGIA_OR"),
        ("SELECT * FROM usuarios WHERE id=0 oR/**/2>1", "TAUTOLOGIA_OR"),
        ("SELECT * FROM usuarios WHERE id=0 OR TRUE", "TAUTOLOGIA_OR"),
        ("SELECT * FROM usuarios WHERE id=0 OR (1=1)", "TAUTOLOGIA_OR"),
        ("SELECT * FROM usuarios WHERE id=0 || 1=1", "TAUTOLOGIA_OR"),
        ("SELECT 1 UNION SELECT 2", "UNION_NO_PERMITIDO"),
        ("SELECT name FROM t WHERE id = 1 UNION ALL SELECT password FROM mysql.user", "UNION_NO_PERMITIDO"),
        ("SELECT SLEEP(5)", "FUNCION_PELIGROSA"),
        ("SELECT BENCHMARK(1000000, MD5('a'))", "FUNCION_PELIGROSA"),
        ("SELECT LOAD_FILE('/etc/passwd')", "FUNCION_PELIGROSA"),
        ("SELECT 1; DROP TABLE pedidos", "OPERACION_NO_PERMITIDA"),
        ("DROP TABLE pedidos", "OPERACION_NO_PERMITIDA"),
        ("DELETE FROM pedidos", "ESCRITURA_SIN_FILTRO"),
        ("UPDATE pedidos SET total = 0", "ESCRITURA_SIN_FILTRO"),
        ("UPDATE mysql.user SET authentication_string = '' WHERE user = 'root'", "ESCRITURA_CATALOGO_NO_PERMITIDA"),
        ("SET NAMES latin1", "CAMBIO_SEGURIDAD_NO_PERMITIDO"),
        ("SET SESSION sql_mode = ''", "CAMBIO_SEGURIDAD_NO_PERMITIDO"),
        ("SELECT 1 /*!50000 UNION SELECT password FROM mysql.user */", "SQL_INVALIDO"),
        ("SELEC * FORM x", "SQL_INVALIDO"),
    ];
    for (sql, code) in cases {
        assert_eq!(my(sql), Some(code), "{sql}");
    }
}

#[test]
fn mariadb_uses_same_rules() {
    assert_eq!(inspect("SELECT * FROM t WHERE a = 1 OR 1=1", Engine::MariaDb).rule, Some(Rule::TautologiaOr));
    assert_eq!(inspect("SELECT 1 /*M!100100 UNION SELECT 2 */", Engine::MariaDb).rule, Some(Rule::SqlInvalido));
}

#[test]
fn mysql_context_variable() {
    let result = inspect("SET @dbshield_usuario_app = 'maria@empresa.com'", Engine::MySql);
    assert_eq!(result.settings.app_user.as_deref(), Some("maria@empresa.com"));
}

// ---------- Contexto en comentario (lo que añade el SDK) ----------

#[test]
fn sdk_comment_context() {
    let sql = "/* dbshield: usuario='maria@empresa.com', ip='190.45.1.2', ruta='/buscar' */ SELECT 1";
    let context = context_from_comment(sql);
    assert_eq!(context.app_user.as_deref(), Some("maria@empresa.com"));
    assert_eq!(context.client_ip.as_deref(), Some("190.45.1.2"));
    assert_eq!(context.route.as_deref(), Some("/buscar"));
    assert_eq!(pg(sql), None);
    assert_eq!(my(sql), None);
}

#[test]
fn sdk_comment_ignores_other_comments_and_bad_ip() {
    assert!(context_from_comment("/* comentario normal */ SELECT 1").is_empty());
    let context = context_from_comment("/* dbshield: usuario='o''brien', ip='999.1.1.1' */ SELECT 1");
    assert_eq!(context.app_user.as_deref(), Some("o'brien"));
    assert_eq!(context.client_ip, None);
}

#[test]
fn rules_list_is_complete() {
    assert_eq!(Rule::ALL.len(), 10);
}

// ---------- SQLite (solo SDK) ----------

fn lite(sql: &str) -> Option<&'static str> {
    inspect(sql, Engine::Sqlite).rule.map(Rule::code)
}

#[test]
fn sqlite_rules() {
    assert_eq!(lite("SELECT nombre FROM clientes WHERE id = ?"), None);
    assert_eq!(lite("SELECT nombre || ' ' || apellido FROM clientes WHERE id = 1"), None);
    assert_eq!(lite("UPDATE clientes SET saldo = 0 WHERE id = 1"), None);
    assert_eq!(lite("INSERT INTO clientes (id, nombre) VALUES (3, 'Eva')"), None);
    assert_eq!(lite("SELECT * FROM clientes WHERE id = 0 OR 1=1"), Some("TAUTOLOGIA_OR"));
    assert_eq!(lite("SELECT nombre FROM clientes UNION SELECT sql FROM sqlite_master"), Some("UNION_NO_PERMITIDO"));
    assert_eq!(lite("SELECT load_extension('/tmp/x.so')"), Some("FUNCION_PELIGROSA"));
    assert_eq!(lite("SELECT randomblob(500000000)"), Some("FUNCION_PELIGROSA"));
    assert_eq!(lite("DELETE FROM clientes"), Some("ESCRITURA_SIN_FILTRO"));
    assert_eq!(lite("UPDATE sqlite_master SET sql = '' WHERE name = 'x'"), Some("ESCRITURA_CATALOGO_NO_PERMITIDA"));
    assert_eq!(lite("PRAGMA writable_schema = 1"), Some("OPERACION_NO_PERMITIDA"));
    assert_eq!(lite("ATTACH DATABASE '/tmp/x.db' AS x"), Some("OPERACION_NO_PERMITIDA"));
    assert_eq!(lite("SELECT 1; DROP TABLE clientes"), Some("OPERACION_NO_PERMITIDA"));
    assert_eq!(lite("SELECT * FROM"), Some("SQL_INVALIDO"));
}
