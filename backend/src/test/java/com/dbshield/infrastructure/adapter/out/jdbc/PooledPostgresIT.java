package com.dbshield.infrastructure.adapter.out.jdbc;

import static org.junit.jupiter.api.Assertions.*;

import com.dbshield.domain.model.ClientDatabase;
import com.dbshield.domain.model.DbType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/** PostgreSQL real con TLS verificado (CA propia): -Ddbshield.it.pg=host:puerto -Ddbshield.it.ca=/ruta/ca.pem */
@EnabledIfSystemProperty(named = "dbshield.it.pg", matches = ".+")
class PooledPostgresIT {
    @Test
    void poolKeepsVerifiedTlsAndReusesConnections() throws Exception {
        String[] hp = System.getProperty("dbshield.it.pg").split(":");
        ClientDatabase db = ClientDatabase.builder().id(42L).dbType(DbType.POSTGRES).host(hp[0]).port(Integer.parseInt(hp[1]))
                .dbName("ventas").username("app").encryptedPassword("app-pw").sslEnabled(true)
                .sslCaPem(Files.readString(Path.of(System.getProperty("dbshield.it.ca")))).build();
        var pools = new ClientConnectionPools(10, 2, 10,
                new StaticListableBeanFactory().getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class));
        var connector = new SelectedDatabaseConnection(pools);
        try {
            int pid;
            try (Connection c = connector.open(db); var s = c.createStatement();
                 var rs = s.executeQuery("SELECT pg_backend_pid(), ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()")) {
                rs.next();
                pid = rs.getInt(1);
                assertTrue(rs.getBoolean(2), "la conexión del pool debe usar TLS");
            }
            for (int i = 0; i < 20; i++) {
                try (Connection c = connector.open(db); var s = c.createStatement(); var rs = s.executeQuery("SELECT pg_backend_pid()")) {
                    rs.next();
                    assertEquals(pid, rs.getInt(1), "20 operaciones seguidas, una sola conexión física");
                }
            }
            try (Connection fresh = connector.openIsolated(db); var s = fresh.createStatement(); var rs = s.executeQuery("SELECT pg_backend_pid()")) {
                rs.next();
                assertNotEquals(pid, rs.getInt(1), "openIsolated nunca usa el pool");
            }
            var wrongCa = ClientDatabase.builder().id(43L).dbType(DbType.POSTGRES).host(hp[0]).port(Integer.parseInt(hp[1]))
                    .dbName("ventas").username("app").encryptedPassword("app-pw").sslEnabled(true)
                    .sslCaPem(Files.readString(Path.of(System.getProperty("dbshield.it.otherca")))).build();
            var e = assertThrows(java.sql.SQLException.class, () -> connector.open(wrongCa).close());
            assertTrue(String.valueOf(e.getMessage()).toLowerCase().contains("ssl") || e.getSQLState().startsWith("08"), e.toString());
        } finally {
            pools.destroy();
        }
    }
}
