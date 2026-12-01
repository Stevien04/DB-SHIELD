package com.dbshield.infrastructure.adapter.out.jdbc;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class ClientConnectionPoolsTest {
    private ClientConnectionPools pools;

    private ClientConnectionPools pools(int maxPools, long idleMinutes) {
        pools = new ClientConnectionPools(maxPools, 2, idleMinutes,
                new StaticListableBeanFactory().getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class));
        return pools;
    }

    @AfterEach
    void close() {
        if (pools != null) pools.destroy();
    }

    private static Properties credentials(String password) {
        Properties p = new Properties();
        p.setProperty("user", "sa");
        p.setProperty("password", password);
        return p;
    }

    private static String url(String name) {
        return "jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1";
    }

    private static String session(Connection c) throws SQLException {
        try (var s = c.createStatement(); var rs = s.executeQuery("SELECT SESSION_ID()")) {
            rs.next();
            return rs.getString(1);
        }
    }

    @Test
    void reusesTheSamePhysicalConnection() throws Exception {
        var pools = pools(10, 10);
        String first;
        try (Connection c = pools.borrow("db1", url("pool_a"), credentials(""))) {
            first = session(c);
            c.setAutoCommit(false);
            c.setReadOnly(true);
        }
        try (Connection c = pools.borrow("db1", url("pool_a"), credentials(""))) {
            assertEquals(first, session(c), "debe reutilizar la conexión");
            assertTrue(c.getAutoCommit(), "Hikari restaura autocommit al devolverla");
            assertFalse(c.isReadOnly());
        }
        assertEquals(1, pools.poolCount());
    }

    @Test
    void neverMoreThanMaxConnectionsPerDatabase() throws Exception {
        var pools = pools(10, 10);
        try (Connection a = pools.borrow("db1", url("pool_b"), credentials(""));
             Connection b = pools.borrow("db1", url("pool_b"), credentials(""))) {
            assertNotEquals(session(a), session(b));
            assertEquals(2.0, pools.connections(true));
        }
        assertEquals(0.0, pools.connections(true));
    }

    @Test
    void changedCredentialsOpenANewPoolAndCloseTheOld() throws Exception {
        var pools = pools(10, 10);
        try (Connection c = pools.borrow("db7", url("pool_c"), credentials(""))) {
            try (var s = c.createStatement()) {
                s.execute("CREATE USER IF NOT EXISTS otro PASSWORD 'clave'");
                s.execute("ALTER USER sa SET PASSWORD 'nueva'");
            }
        }
        // Mismo id, contraseña nueva: pool nuevo, el viejo se cierra.
        try (Connection c = pools.borrow("db7", url("pool_c"), credentials("nueva"))) {
            assertNotNull(session(c));
        }
        assertEquals(1, pools.poolCount());
        assertNotEquals(ClientConnectionPools.fingerprint(url("x"), credentials("a")),
                ClientConnectionPools.fingerprint(url("x"), credentials("b")));
        assertFalse(ClientConnectionPools.fingerprint(url("x"), credentials("secreta")).contains("secreta"));
    }

    @Test
    void wrongPasswordSurfacesTheRealError() throws Exception {
        var pools = pools(10, 10);
        try (Connection c = pools.borrow("db2", url("pool_d"), credentials(""))) {
            try (var s = c.createStatement()) {
                s.execute("ALTER USER sa SET PASSWORD 'correcta'");
            }
        }
        long start = System.nanoTime();
        SQLException e = assertThrows(SQLException.class,
                () -> pools.borrow("db2", url("pool_d"), credentials("mala")).close());
        assertEquals("28000", e.getSQLState(), e.toString());
        assertTrue((System.nanoTime() - start) / 1_000_000 < 7_000);
    }

    @Test
    void evictsTheLeastRecentlyUsedPoolWhenFull() throws Exception {
        var pools = pools(2, 10);
        pools.borrow("dbA", url("pool_e1"), credentials("")).close();
        Thread.sleep(5);
        pools.borrow("dbB", url("pool_e2"), credentials("")).close();
        Thread.sleep(5);
        pools.borrow("dbA", url("pool_e1"), credentials("")).close();
        Thread.sleep(5);
        pools.borrow("dbC", url("pool_e3"), credentials("")).close();
        assertEquals(2, pools.poolCount());
        // dbA sigue (se usó después de dbB), dbB fue el cerrado.
        pools.borrow("dbA", url("pool_e1"), credentials("")).close();
        assertEquals(2, pools.poolCount());
    }

    @Test
    void idlePoolsAreClosedButNotWhileInUse() throws Exception {
        var pools = pools(10, 1);
        try (Connection busy = pools.borrow("dbBusy", url("pool_f1"), credentials(""))) {
            pools.borrow("dbIdle", url("pool_f2"), credentials("")).close();
            var field = ClientConnectionPools.class.getDeclaredField("pools");
            field.setAccessible(true);
            for (Object pool : ((java.util.Map<?, ?>) field.get(pools)).values()) {
                var lastUsed = pool.getClass().getDeclaredField("lastUsed");
                lastUsed.setAccessible(true);
                lastUsed.setLong(pool, 0L);
            }
            pools.closeIdle();
            assertEquals(1, pools.poolCount(), "el pool en uso no se cierra");
            assertNotNull(session(busy));
        }
        pools.closeIdle();
        assertEquals(0, pools.poolCount());
    }
}
