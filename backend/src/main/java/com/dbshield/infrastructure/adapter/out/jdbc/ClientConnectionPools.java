package com.dbshield.infrastructure.adapter.out.jdbc;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Pools pequeños para las bases de los clientes. Antes cada consulta interna (monitor en
 * vivo, cuarentena, auditoría, metadatos) abría una conexión nueva con su handshake TLS y
 * su autenticación. Ahora se reutilizan, con límites para atender muchas bases sin
 * consumir de más:
 * <ul>
 *   <li>pocas conexiones por base ({@code max-connections}, 2 por defecto) y 0 en reposo:
 *       una base sin actividad no ocupa conexiones;</li>
 *   <li>un máximo de pools ({@code max-pools}); al llenarse se cierra el que lleva más
 *       tiempo sin usarse;</li>
 *   <li>un pool sin uso durante {@code idle-minutes} se cierra.</li>
 * </ul>
 * La clave incluye una huella SHA-256 de la URL, el usuario, la contraseña y la CA: si
 * cambian las credenciales, se abre un pool nuevo y el viejo se cierra solo. La contraseña
 * nunca queda en la clave ni en el nombre del pool.
 *
 * <p>Solo se usan para SQL del propio backend. Las consultas que escribe una persona
 * (monitor manual, API de integración) van por conexiones sin pool, porque podrían dejar
 * estado de sesión ({@code set_config}, variables) a la siguiente operación.
 */
@Slf4j
@Component
public class ClientConnectionPools implements DisposableBean {
    private final Map<String, Pool> pools = new ConcurrentHashMap<>();
    private final int maxPools;
    private final int maxConnections;
    private final long idleMillis;

    private static final class Pool {
        final HikariDataSource dataSource;
        volatile long lastUsed = System.currentTimeMillis();

        Pool(HikariDataSource dataSource) {
            this.dataSource = dataSource;
        }

        int active() {
            var bean = dataSource.getHikariPoolMXBean();
            return bean == null ? 0 : bean.getActiveConnections();
        }

        int total() {
            var bean = dataSource.getHikariPoolMXBean();
            return bean == null ? 0 : bean.getTotalConnections();
        }
    }

    public ClientConnectionPools(
            @Value("${dbshield.client-pools.max-pools:100}") int maxPools,
            @Value("${dbshield.client-pools.max-connections:2}") int maxConnections,
            @Value("${dbshield.client-pools.idle-minutes:10}") long idleMinutes,
            ObjectProvider<MeterRegistry> registry) {
        this.maxPools = Math.max(1, maxPools);
        this.maxConnections = Math.max(1, maxConnections);
        this.idleMillis = Math.max(1, idleMinutes) * 60_000;
        registry.ifAvailable(r -> {
            Gauge.builder("dbshield_client_pools", pools, Map::size)
                    .description("Pools abiertos hacia bases de clientes").register(r);
            Gauge.builder("dbshield_client_pool_connections", this, p -> p.connections(false))
                    .description("Conexiones abiertas hacia bases de clientes").register(r);
            Gauge.builder("dbshield_client_pool_connections_active", this, p -> p.connections(true))
                    .description("Conexiones en uso hacia bases de clientes").register(r);
        });
    }

    /** Conexión del pool de esa base; {@code close()} la devuelve al pool. */
    public Connection borrow(String scope, String url, Properties properties) throws SQLException {
        String key = scope + ":" + fingerprint(url, properties);
        Pool pool = pools.computeIfAbsent(key, k -> {
            evictIfFull();
            return new Pool(create(scope, url, properties));
        });
        pool.lastUsed = System.currentTimeMillis();
        closeOlderVersions(scope, key);
        try {
            return pool.dataSource.getConnection();
        } catch (SQLTransientConnectionException timeout) {
            // Hikari envuelve el error real (contraseña, TLS, red): se devuelve el original.
            if (timeout.getCause() instanceof SQLException cause) throw cause;
            throw timeout;
        }
    }

    public int poolCount() {
        return pools.size();
    }

    double connections(boolean activeOnly) {
        return pools.values().stream().mapToInt(p -> activeOnly ? p.active() : p.total()).sum();
    }

    /** Cierra los pools sin uso reciente (y sin conexiones prestadas). */
    @Scheduled(fixedDelayString = "${dbshield.client-pools.sweep-ms:60000}")
    public void closeIdle() {
        long limit = System.currentTimeMillis() - idleMillis;
        pools.entrySet().removeIf(entry -> {
            Pool pool = entry.getValue();
            if (pool.lastUsed < limit && pool.active() == 0) {
                pool.dataSource.close();
                return true;
            }
            return false;
        });
    }

    @Override
    public void destroy() {
        pools.values().forEach(p -> p.dataSource.close());
        pools.clear();
    }

    private HikariDataSource create(String scope, String url, Properties properties) {
        HikariConfig config = new HikariConfig();
        config.setPoolName("dbshield-client-" + scope.replaceAll("[^A-Za-z0-9_-]", "_"));
        config.setJdbcUrl(url);
        config.setDataSourceProperties(properties);
        config.setMaximumPoolSize(maxConnections);
        config.setMinimumIdle(0);
        config.setIdleTimeout(60_000);
        config.setMaxLifetime(600_000);
        config.setConnectionTimeout(6_000); // el driver ya corta a los 5 s
        // Sin conexión de prueba al crear el pool: los errores llegan en borrow() como SQLException.
        config.setInitializationFailTimeout(-1);
        config.setRegisterMbeans(false);
        return new HikariDataSource(config);
    }

    /** Si cambió la configuración de una base, su pool anterior se cierra al quedar libre. */
    private void closeOlderVersions(String scope, String currentKey) {
        pools.entrySet().removeIf(entry -> {
            if (entry.getKey().startsWith(scope + ":") && !entry.getKey().equals(currentKey) && entry.getValue().active() == 0) {
                entry.getValue().dataSource.close();
                return true;
            }
            return false;
        });
    }

    private void evictIfFull() {
        while (pools.size() >= maxPools) {
            var oldest = pools.entrySet().stream()
                    .filter(e -> e.getValue().active() == 0)
                    .min((a, b) -> Long.compare(a.getValue().lastUsed, b.getValue().lastUsed));
            if (oldest.isEmpty()) {
                log.warn("Todos los pools de bases de clientes están en uso; se supera temporalmente el máximo ({})", maxPools);
                return;
            }
            Pool removed = pools.remove(oldest.get().getKey());
            if (removed != null) removed.dataSource.close();
        }
    }

    static String fingerprint(String url, Properties properties) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(url.getBytes(StandardCharsets.UTF_8));
            for (var entry : new TreeMap<>(properties).entrySet()) {
                digest.update((entry.getKey() + "=" + entry.getValue() + "\u0000").getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest(), 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
