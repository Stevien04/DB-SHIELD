package com.dbshield.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** H2 en modo PostgreSQL como base; un envoltorio interno anota el SQL que llega al driver. */
class DbShieldDataSourceTest {
    private final List<String> sent = new ArrayList<>();
    private DataSource recording;
    private final List<BlockedQuery> alerts = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:t" + System.nanoTime() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        try (Connection c = h2.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE clientes (id INT PRIMARY KEY, nombre VARCHAR(50), saldo INT)");
            s.execute("INSERT INTO clientes VALUES (1, 'Ana', 100), (2, 'Luis', 50)");
        }
        recording = recordingDataSource(h2);
    }

    private DbShieldDataSource shield(Mode mode) {
        return DbShieldDataSource.wrap(recording).engine(Engine.POSTGRESQL).mode(mode).listener(alerts::add).build();
    }

    @Test
    void legitimateQueryRunsWithContext() throws Exception {
        try (var scope = DbShieldContext.open("maria@empresa.com", "190.45.1.2", "/buscar");
             Connection c = shield(Mode.BLOCK).getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT nombre FROM clientes WHERE id = ?")) {
            ps.setInt(1, 2);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals("Luis", rs.getString(1));
            }
        }
        assertEquals("/* dbshield: usuario='maria@empresa.com', ip='190.45.1.2', ruta='/buscar' */ "
                + "SELECT nombre FROM clientes WHERE id = ?", sent.get(0));
        assertTrue(alerts.isEmpty());
    }

    @Test
    void withoutContextTheSqlIsUnchanged() throws Exception {
        try (Connection c = shield(Mode.BLOCK).getConnection(); Statement s = c.createStatement()) {
            s.executeQuery("SELECT 1 FROM clientes WHERE id = 1").close();
        }
        assertEquals(List.of("SELECT 1 FROM clientes WHERE id = 1"), sent);
    }

    @Test
    void blockModeStopsTheQueryBeforeTheDriver() throws Exception {
        try (var scope = DbShieldContext.open("atacante", "203.0.113.9", "/login");
             Connection c = shield(Mode.BLOCK).getConnection();
             Statement s = c.createStatement()) {
            SqlBlockedException e = assertThrows(SqlBlockedException.class,
                    () -> s.executeQuery("SELECT * FROM clientes WHERE nombre = '' OR '1'='1'"));
            assertEquals("TAUTOLOGIA_OR", e.getRule());
            assertEquals("42501", e.getSQLState());
            assertThrows(SqlBlockedException.class, () -> c.prepareStatement("DELETE FROM clientes"));
            assertThrows(SqlBlockedException.class, () -> s.addBatch("SELECT pg_sleep(10)"));
            assertThrows(SqlBlockedException.class, () -> s.executeUpdate("UPDATE clientes SET saldo = 0"));
            // La conexión sigue sirviendo.
            try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM clientes")) {
                rs.next();
                assertEquals(2, rs.getInt(1));
            }
        }
        assertTrue(sent.stream().noneMatch(sql -> sql.contains("OR") || sql.contains("DELETE") || sql.contains("pg_sleep")));
        assertEquals(4, alerts.size());
        BlockedQuery first = alerts.get(0);
        assertEquals("TAUTOLOGIA_OR", first.rule());
        assertEquals("atacante", first.context().user());
        assertTrue(first.blocked());
        assertFalse(first.toString().contains("SELECT"), "el aviso no lleva SQL");
    }

    @Test
    void detectModeLetsItThroughAndWarns() throws Exception {
        try (Connection c = shield(Mode.DETECT).getConnection(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM clientes WHERE id = 0 OR 1=1")) {
            rs.next();
            assertEquals(2, rs.getInt(1));
        }
        assertEquals(1, alerts.size());
        assertFalse(alerts.get(0).blocked());
    }

    @Test
    void offModeOnlyAddsContext() throws Exception {
        try (var scope = DbShieldContext.open("ana", null, null);
             Connection c = shield(Mode.OFF).getConnection(); Statement s = c.createStatement()) {
            s.executeQuery("SELECT COUNT(*) FROM clientes WHERE id = 0 OR 1=1").close();
        }
        assertTrue(sent.get(0).startsWith("/* dbshield: usuario='ana' */ SELECT"));
        assertTrue(alerts.isEmpty());
    }

    @Test
    void wrappersStayConsistent() throws Exception {
        DbShieldDataSource ds = shield(Mode.BLOCK);
        assertTrue(ds.isWrapperFor(JdbcDataSource.class) || ds.isWrapperFor(DataSource.class));
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            assertSame(c, s.getConnection(), "getConnection() no debe saltarse el SDK");
            assertThrows(SqlBlockedException.class, () -> s.getConnection().createStatement().execute("SELECT 1 UNION SELECT 2"));
            PreparedStatement ps = c.prepareStatement("SELECT 1");
            assertTrue(Proxy.isProxyClass(ps.getClass()));
            assertSame(c, ps.getConnection());
            CallableStatement cs = c.prepareCall("SELECT 1");
            assertNotNull(cs);
            assertNotNull(c.unwrap(org.h2.jdbc.JdbcConnection.class));
        }
    }

    @Test
    void autodetectionSkipsUnknownEngines() throws Exception {
        DbShieldDataSource ds = DbShieldDataSource.wrap(recording).listener(alerts::add).build();
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            // H2 no es un motor del núcleo: no se revisa (solo contexto).
            s.executeQuery("SELECT COUNT(*) FROM clientes WHERE id = 0 OR 1=1").close();
        }
        assertTrue(alerts.isEmpty());
    }

    private DataSource recordingDataSource(JdbcDataSource h2) {
        return (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DataSource.class},
                (proxy, method, args) -> {
                    Object result = method.invoke(h2, args);
                    if (result instanceof Connection connection) {
                        return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class},
                                (p, m, a) -> {
                                    if (a != null && a.length > 0 && a[0] instanceof String sql
                                            && m.getName().startsWith("prepare")) {
                                        sent.add(sql);
                                    }
                                    Object r = invoke(connection, m, a);
                                    if (r instanceof Statement st && m.getName().equals("createStatement")) {
                                        return Proxy.newProxyInstance(getClass().getClassLoader(),
                                                new Class<?>[] {Statement.class}, (p2, m2, a2) -> {
                                                    if (a2 != null && a2.length > 0 && a2[0] instanceof String sql) {
                                                        sent.add(sql);
                                                    }
                                                    return invoke(st, m2, a2);
                                                });
                                    }
                                    return r;
                                });
                    }
                    return result;
                });
    }

    private static Object invoke(Object target, java.lang.reflect.Method m, Object[] a) throws Throwable {
        try {
            return m.invoke(target, a);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
