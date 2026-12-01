package com.dbshield.sdk;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class JdbcSqlTest {
    private static String pg(String sql) {
        return JdbcSql.normalize(sql, Engine.POSTGRESQL);
    }

    @Test
    void postgresPlaceholders() {
        assertEquals("SELECT a FROM t WHERE id = $1 AND b = $2", pg("SELECT a FROM t WHERE id = ? AND b = ?"));
        assertEquals("SELECT data ? 'k' FROM t WHERE id = $1", pg("SELECT data ?? 'k' FROM t WHERE id = ?"));
        assertEquals("SELECT '?', \"col?\", $$ ? $$, $f$ ? $f$ FROM t WHERE id = $1",
                pg("SELECT '?', \"col?\", $$ ? $$, $f$ ? $f$ FROM t WHERE id = ?"));
        assertEquals("SELECT 1 -- ?\n, $1 /* ? /* ? */ ? */", pg("SELECT 1 -- ?\n, ? /* ? /* ? */ ? */"));
        assertEquals("SELECT E'\\' ?' , $1", pg("SELECT E'\\' ?' , ?"));
        assertEquals("SELECT 'it''s ?', $1", pg("SELECT 'it''s ?', ?"));
    }

    @Test
    void mysqlKeepsQuestionMarks() {
        assertEquals("SELECT 'a\\' ?', `c?` FROM t WHERE id = ?",
                JdbcSql.normalize("SELECT 'a\\' ?', `c?` FROM t WHERE id = ?", Engine.MYSQL));
    }

    private static String squash(String sql) {
        return sql.replaceAll("\\s+", " ").trim();
    }

    @Test
    void jdbcEscapes() {
        assertEquals("SELECT now() FROM t WHERE d > '2024-01-01'", squash(pg("SELECT {fn now()} FROM t WHERE d > {d '2024-01-01'}")));
        assertEquals("SELECT f($1)", squash(pg("{call f(?)}")));
        assertEquals("SELECT f($1)", squash(pg("{ ? = call f(?)}")));
        assertEquals("CALL p(?)", squash(JdbcSql.normalize("{call p(?)}", Engine.MYSQL)));
        assertEquals("SELECT a FROM t WHERE a LIKE 'x!%' ESCAPE '!'", squash(pg("SELECT a FROM t WHERE a LIKE 'x!%' {escape '!'}")));
        assertEquals("SELECT '{1,2}'::int[], ARRAY[1] FROM t", squash(pg("SELECT '{1,2}'::int[], ARRAY[1] FROM t")));
    }

    @Test
    void normalizedSqlIsWhatTheCoreJudges() {
        assertNull(SqlInspector.inspect(pg("SELECT nombre FROM clientes WHERE id = ? AND x ?? 'k'"), Engine.POSTGRESQL).rule());
        assertEquals("TAUTOLOGIA_OR",
                SqlInspector.inspect(pg("SELECT * FROM clientes WHERE id = ? OR 1=1"), Engine.POSTGRESQL).rule());
        assertNull(SqlInspector.inspect(pg("SELECT {fn lower(nombre)} FROM clientes WHERE id = ?"), Engine.POSTGRESQL).rule());
    }
}
