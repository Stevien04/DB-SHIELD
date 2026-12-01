package com.dbshield.sdk;

import static org.junit.jupiter.api.Assertions.*;

import com.mysql.cj.jdbc.MysqlDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * Bases reales levantadas por {@code test/integration.sh}:
 * PostgreSQL detrás del agente ({@code -Ddbshield.it.postgres=host:puerto}) y MySQL 8
 * ({@code -Ddbshield.it.mysql=host:puerto}).
 */
class RealDatabasesIT {
    private static PGSimpleDataSource postgres() {
        String[] hp = System.getProperty("dbshield.it.postgres").split(":");
        PGSimpleDataSource pg = new PGSimpleDataSource();
        pg.setServerNames(new String[] {hp[0]});
        pg.setPortNumbers(new int[] {Integer.parseInt(hp[1])});
        pg.setDatabaseName("ventas");
        pg.setUser("app");
        pg.setPassword("app-pw");
        return pg;
    }

    @Test
    @EnabledIfSystemProperty(named = "dbshield.it.postgres", matches = ".+")
    void postgresThroughTheAgent() throws Exception {
        DbShieldDataSource ds = DbShieldDataSource.wrap(postgres()).listener(q -> {}).build();
        try (var scope = DbShieldContext.open("maria@empresa.com", "190.45.10.20", "/clientes/buscar");
             Connection c = ds.getConnection()) {
            // Sentencias reales de pgJDBC: ?, ?? (operador jsonb) y escapes {fn}.
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT {fn lower(nombre)} FROM clientes WHERE id = ? AND datos ?? 'vip'")) {
                ps.setInt(1, 1);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("ana", rs.getString(1));
                }
            }
            // Bloqueo local: no llega al agente.
            try (Statement s = c.createStatement()) {
                assertEquals("TAUTOLOGIA_OR", assertThrows(SqlBlockedException.class,
                        () -> s.executeQuery("SELECT * FROM clientes WHERE id = 0 OR 1=1")).getRule());
            }
        }
        // Valores hostiles en el contexto no rompen ni cambian la consulta.
        try (var scope = DbShieldContext.open("x*/ OR 1=1; DROP TABLE clientes; --", "1.2.3.4' OR '1", "/a'b");
             Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM clientes WHERE id > ?")) {
            ps.setInt(1, 0);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                assertEquals(2, rs.getInt(1));
            }
        }
        // Solo contexto: el agente es quien bloquea, y su evento lleva usuario, IP y ruta del SDK.
        DbShieldDataSource contextOnly = DbShieldDataSource.wrap(postgres()).mode(Mode.OFF).build();
        try (var scope = DbShieldContext.open("atacante@empresa.com", "203.0.113.7", "/login");
             Connection c = contextOnly.getConnection(); Statement s = c.createStatement()) {
            SQLException e = assertThrows(SQLException.class,
                    () -> s.executeQuery("SELECT * FROM clientes WHERE nombre = '' OR 'a'='a'"));
            assertEquals("42501", e.getSQLState());
            assertTrue(e.getMessage().contains("TAUTOLOGIA_OR"), e.getMessage());
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "dbshield.it.mysql", matches = ".+")
    void mysql8() throws Exception {
        String[] hp = System.getProperty("dbshield.it.mysql").split(":");
        MysqlDataSource my = new MysqlDataSource();
        my.setUrl("jdbc:mysql://" + hp[0] + ":" + hp[1] + "/ventas?allowPublicKeyRetrieval=true&useSSL=false"
                + "&useServerPrepStmts=true");
        my.setUser("app");
        my.setPassword("app-pw");
        DbShieldDataSource ds = DbShieldDataSource.wrap(my).listener(q -> {}).build();
        try (var scope = DbShieldContext.open("maria@empresa.com", "190.45.10.20", "/buscar");
             Connection c = ds.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT nombre FROM clientes WHERE id = ? AND nombre <> '?'")) {
                ps.setInt(1, 2);
                try (ResultSet rs = ps.executeQuery()) {
                    assertTrue(rs.next());
                    assertEquals("Luis", rs.getString(1));
                }
            }
            try (Statement s = c.createStatement()) {
                assertEquals("FUNCION_PELIGROSA", assertThrows(SqlBlockedException.class,
                        () -> s.executeQuery("SELECT SLEEP(5)")).getRule());
                assertEquals("TAUTOLOGIA_OR", assertThrows(SqlBlockedException.class,
                        () -> s.executeQuery("SELECT * FROM clientes WHERE id = 0 || 1=1")).getRule());
                assertEquals("SQL_INVALIDO", assertThrows(SqlBlockedException.class,
                        () -> s.executeQuery("SELECT 1 /*!50000 UNION SELECT 2 */")).getRule());
                try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM clientes")) {
                    rs.next();
                    assertEquals(2, rs.getInt(1));
                }
            }
        }
    }
}
