package com.dbshield.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;

/** SQLite real (sqlite-jdbc). Aquí no hay agente posible: el SDK es la protección. */
class SqliteTest {
    @TempDir
    Path dir;

    @Test
    void protectsSqlite() throws Exception {
        SQLiteDataSource sqlite = new SQLiteDataSource();
        sqlite.setUrl("jdbc:sqlite:" + dir.resolve("app.db"));
        // El esquema lo crea la migración, fuera de DB-Shield (CREATE no está permitido a la app).
        try (Connection c = sqlite.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE clientes (id INTEGER PRIMARY KEY, nombre TEXT, saldo INTEGER)");
        }
        DbShieldDataSource ds = DbShieldDataSource.wrap(sqlite).listener(q -> {}).build();
        try (var scope = DbShieldContext.open("maria@empresa.com", "190.45.1.2", "/buscar");
             Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            assertEquals("OPERACION_NO_PERMITIDA", assertThrows(SqlBlockedException.class,
                    () -> s.execute("CREATE TABLE otra (id INTEGER)")).getRule());
            assertEquals(2, s.executeUpdate("INSERT INTO clientes VALUES (1, 'Ana', 100), (2, 'Luis', 50)"));
            try (PreparedStatement ps = c.prepareStatement("SELECT nombre || '!' FROM clientes WHERE id = ?")) {
                ps.setInt(1, 1);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("Ana!", rs.getString(1));
                }
            }
            assertEquals("TAUTOLOGIA_OR", assertThrows(SqlBlockedException.class,
                    () -> s.executeQuery("SELECT * FROM clientes WHERE nombre = '' OR 'a'='a'")).getRule());
            assertEquals("OPERACION_NO_PERMITIDA", assertThrows(SqlBlockedException.class,
                    () -> s.execute("PRAGMA writable_schema = 1")).getRule());
            assertEquals("FUNCION_PELIGROSA", assertThrows(SqlBlockedException.class,
                    () -> s.executeQuery("SELECT load_extension('/tmp/x.so')")).getRule());
            assertEquals("OPERACION_NO_PERMITIDA", assertThrows(SqlBlockedException.class,
                    () -> s.execute("ATTACH DATABASE '" + dir.resolve("otra.db") + "' AS x")).getRule());
            assertEquals("ESCRITURA_SIN_FILTRO", assertThrows(SqlBlockedException.class,
                    () -> s.executeUpdate("DELETE FROM clientes")).getRule());
            try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM clientes")) {
                rs.next();
                assertEquals(2, rs.getInt(1));
            }
        }
        assertFalse(Files.exists(dir.resolve("otra.db")));
    }
}
