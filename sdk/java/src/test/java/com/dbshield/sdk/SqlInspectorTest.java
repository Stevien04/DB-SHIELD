package com.dbshield.sdk;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class SqlInspectorTest {
    private static String rule(String sql, Engine engine) {
        return SqlInspector.inspect(sql, engine).rule();
    }

    @Test
    void nativeLibraryLoads() {
        assertTrue(SqlInspector.available(), () -> "no cargó: " + SqlInspector.loadError());
        assertEquals("2.0.0", SqlInspector.coreVersion());
    }

    @Test
    void sameRulesAsTheAgent() {
        assertNull(rule("SELECT nombre FROM clientes WHERE id = $1", Engine.POSTGRESQL));
        assertEquals("TAUTOLOGIA_OR", rule("SELECT * FROM clientes WHERE id = 0 OR 1=1", Engine.POSTGRESQL));
        assertEquals("UNION_NO_PERMITIDO", rule("SELECT a FROM t UNION SELECT usename FROM pg_user", Engine.POSTGRESQL));
        assertEquals("FUNCION_PELIGROSA", rule("SELECT pg_sleep(5)", Engine.POSTGRESQL));
        assertEquals("ESCRITURA_SIN_FILTRO", rule("DELETE FROM clientes", Engine.POSTGRESQL));
        assertEquals("OPERACION_NO_PERMITIDA", rule("SELECT 1; DROP TABLE clientes", Engine.POSTGRESQL));
        assertEquals("SQL_INVALIDO", rule("SELEC 1", Engine.POSTGRESQL));
        assertEquals("FUNCION_PELIGROSA", rule("SELECT SLEEP(5)", Engine.MYSQL));
        assertEquals("TAUTOLOGIA_OR", rule("SELECT * FROM t WHERE id = 0 || 1=1", Engine.MYSQL));
        assertEquals("SQL_INVALIDO", rule("SELECT 1 /*M!100100 UNION SELECT 2 */", Engine.MARIADB));
        assertNull(rule("SELECT nombre || ' ' || apellido FROM clientes WHERE id = ?", Engine.SQLITE));
        assertEquals("OPERACION_NO_PERMITIDA", rule("PRAGMA writable_schema = 1", Engine.SQLITE));
        assertEquals("FUNCION_PELIGROSA", rule("SELECT load_extension('/tmp/x.so')", Engine.SQLITE));
    }

    @Test
    void unicodeAndLimits() {
        assertNull(rule("SELECT * FROM clientes WHERE nombre = 'Müller 😀'", Engine.POSTGRESQL));
        assertEquals("CONSULTA_DEMASIADO_GRANDE", rule("SELECT '" + "x".repeat(70_000) + "'", Engine.POSTGRESQL));
    }

    @Test
    void repeatedQueriesUseTheCache() {
        var before = SqlInspector.cacheStats();
        for (int i = 0; i < 5; i++) {
            assertNull(rule("/* dbshield: usuario='u" + i + "' */ SELECT nombre FROM cache_test WHERE id = $1", Engine.POSTGRESQL));
            assertEquals("TAUTOLOGIA_OR", rule("SELECT * FROM cache_test WHERE id = 0 OR 1=1", Engine.POSTGRESQL));
        }
        var after = SqlInspector.cacheStats();
        assertEquals(8, after.hits() - before.hits());
        assertEquals(2, after.misses() - before.misses());
    }

    @Test
    void engineDetection() {
        assertEquals(Engine.POSTGRESQL, Engine.fromProduct("PostgreSQL", "16.4"));
        assertEquals(Engine.MYSQL, Engine.fromProduct("MySQL", "8.0.40"));
        assertEquals(Engine.MARIADB, Engine.fromProduct("MySQL", "11.4.2-MariaDB"));
        assertEquals(Engine.MARIADB, Engine.fromProduct("MariaDB", "11.4.2"));
        assertEquals(Engine.SQLITE, Engine.fromProduct("SQLite", "3.46"));
        assertNull(Engine.fromProduct("H2", "2.2"));
    }
}
