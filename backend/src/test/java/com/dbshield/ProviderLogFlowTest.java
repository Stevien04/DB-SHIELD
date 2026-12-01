package com.dbshield;

import com.dbshield.infrastructure.adapter.out.audit.AuditHashes;
import com.dbshield.infrastructure.adapter.out.persistence.AuditChainHeadRepository;
import com.dbshield.infrastructure.adapter.out.persistence.AuditLogRepository;
import com.dbshield.infrastructure.adapter.out.persistence.DatabaseConnectionRepository;
import com.dbshield.infrastructure.adapter.out.persistence.ProxyHistoryRepository;
import com.dbshield.infrastructure.adapter.out.persistence.UserRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.AuditChainHead;
import com.dbshield.infrastructure.adapter.out.persistence.entity.DatabaseConnectionEntity;
import com.dbshield.infrastructure.adapter.out.persistence.entity.ProxyHistoryEvent;
import com.dbshield.infrastructure.adapter.out.persistence.entity.UserEntity;
import com.dbshield.infrastructure.observability.ProxyHistoryImporter;
import com.dbshield.infrastructure.observability.SecurityAlertFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Paso 9: el proveedor envía logs con una clave de logs; el backend los pasa al agente
 * (aquí, un agente simulado que responde como el real y deja su evento) y el hallazgo se
 * importa como alerta "fuera de DB-Shield".
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:providerlogs;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS sistema"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ProviderLogFlowTest {
    static final Path EVENTS;
    static final HttpServer AGENT;
    static final AtomicReference<String> RECEIVED = new AtomicReference<>();
    static final AtomicReference<String> QUERY = new AtomicReference<>();
    static final String TOKEN = "t".repeat(64);

    static {
        try {
            EVENTS = Files.createTempDirectory("dbshield-provider-logs");
            Files.writeString(EVENTS.resolve("provider-logs.token"), TOKEN + "\n");
            AGENT = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            AGENT.createContext("/provider-logs", exchange -> {
                boolean authorized = ("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"));
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                byte[] response;
                int status;
                if (!authorized) {
                    status = 401;
                    response = "{\"error\":\"token inválido\"}".getBytes(StandardCharsets.UTF_8);
                } else {
                    RECEIVED.set(body);
                    QUERY.set(exchange.getRequestURI().getQuery());
                    // Lo que haría el agente real: un evento por hallazgo, sin SQL.
                    Path queue = EVENTS.resolve("pending-history");
                    Files.createDirectories(queue);
                    String id = UUID.randomUUID().toString();
                    long connection = Long.parseLong(QUERY.get().replaceAll(".*connection=(\\d+).*", "$1"));
                    Files.writeString(queue.resolve(id + ".json"), "{\"id\":\"" + id + "\",\"database\":\"ventas\",\"username\":\"app\","
                            + "\"origin\":\"203.0.113.9\",\"rule\":\"TAUTOLOGIA_OR\",\"decision\":\"allowed\",\"engine\":\"postgresql\","
                            + "\"source\":\"provider-log\",\"connectionId\":" + connection + ",\"timestamp\":\"2026-11-30T12:00:00Z\",\"agent\":\"rust\"}");
                    status = 200;
                    response = "{\"lines\":2,\"statements\":2,\"findings\":1,\"repeated\":0,\"rules\":[\"TAUTOLOGIA_OR\"]}".getBytes(StandardCharsets.UTF_8);
                }
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, response.length);
                exchange.getResponseBody().write(response);
                exchange.close();
            });
            AGENT.start();
        } catch (Exception error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("DBSHIELD_PROXY_EVENTS_DIR", EVENTS::toString);
        registry.add("DBSHIELD_AGENT_LOGS_URL", () -> "http://127.0.0.1:" + AGENT.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        AGENT.stop(0);
    }

    @Autowired MockMvc web;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder passwords;
    @Autowired DatabaseConnectionRepository connections;
    @Autowired ProxyHistoryRepository history;
    @Autowired ProxyHistoryImporter importer;
    @Autowired AuditLogRepository audits;
    @Autowired AuditChainHeadRepository heads;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    long databaseId;
    long otherDatabaseId;

    /** Las pruebas usan H2 sin Flyway: se crea la tabla de claves con las migraciones V7, V11 y V18. */
    void keysTable() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS sistema.claves_api (
                 id BIGSERIAL PRIMARY KEY, propietario VARCHAR(100) NOT NULL, conexion_id BIGINT,
                 nombre VARCHAR(100) NOT NULL, huella CHAR(64) NOT NULL UNIQUE, prefijo VARCHAR(16) NOT NULL,
                 permite_escritura BOOLEAN NOT NULL DEFAULT FALSE, activa BOOLEAN NOT NULL DEFAULT TRUE,
                 creada TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
                 vence TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP + INTERVAL '30' DAY,
                 alcance VARCHAR(20) NOT NULL DEFAULT 'CONSULTAS',
                 CONSTRAINT claves_api_alcance_chk CHECK (
                    (alcance = 'CONSULTAS' AND conexion_id IS NOT NULL) OR
                    (alcance = 'REPORTES' AND conexion_id IS NULL AND permite_escritura = FALSE) OR
                    (alcance = 'LOGS' AND conexion_id IS NOT NULL AND permite_escritura = FALSE)))""");
    }

    @BeforeEach
    void prepare() {
        keysTable();
        audits.deleteAll();
        heads.deleteAll();
        var head = new AuditChainHead();
        head.setId(1);
        head.setLastHash(AuditHashes.GENESIS);
        heads.saveAndFlush(head);
        var user = users.findByUsername("logs-owner").orElseGet(UserEntity::new);
        user.setUsername("logs-owner");
        user.setPassword(passwords.encode("test-password"));
        user.setRole("USER");
        user.setActive(true);
        users.saveAndFlush(user);
        databaseId = connection("tienda-pg", "POSTGRES");
        otherDatabaseId = connection("tienda-my", "MYSQL");
    }

    long connection(String name, String type) {
        var db = new DatabaseConnectionEntity();
        db.setOwner("logs-owner");
        db.setName(name + UUID.randomUUID());
        db.setHost("db.example.com");
        db.setPort(5432);
        db.setType(type);
        db.setUsername("app");
        db.setEncryptedPassword("x");
        return connections.saveAndFlush(db).getId();
    }

    String token() throws Exception {
        var result = web.perform(post("/api/v1/auth/login").contentType("application/json")
                        .content(json.writeValueAsString(Map.of("username", "logs-owner", "password", "test-password"))))
                .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).path("token").asText();
    }

    String logKey(String jwt, long database) throws Exception {
        var result = web.perform(post("/api/v1/provider-logs/keys").header("Authorization", "Bearer " + jwt)
                        .contentType("application/json").content(json.writeValueAsString(Map.of("databaseId", database, "name", "CloudWatch"))))
                .andExpect(status().isOk()).andReturn();
        String key = json.readTree(result.getResponse().getContentAsString()).path("key").asText();
        assertTrue(key.startsWith("dbl_"));
        return key;
    }

    @Test
    void providerLogsBecomeAnAlertWithoutStoringSql() throws Exception {
        String jwt = token();
        String key = logKey(jwt, databaseId);
        String log = "2026-11-30 12:00:00 UTC:203.0.113.9(1):app@ventas:[5]:LOG:  statement: SELECT * FROM clientes WHERE id = 0 OR 1=1\n";

        web.perform(post("/api/v1/provider-logs/ingest/" + databaseId).header("X-API-Key", key)
                        .contentType("text/plain").content(log))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.findings").value(1))
                .andExpect(jsonPath("$.rules[0]").value("TAUTOLOGIA_OR"));
        assertEquals(log, RECEIVED.get(), "el lote llega intacto al agente");
        assertTrue(QUERY.get().contains("engine=postgresql") && QUERY.get().contains("format=postgres"), QUERY.get());

        importer.importPending();
        List<ProxyHistoryEvent> found = history.findAll().stream().filter(e -> "provider-log".equals(e.getSource())).toList();
        assertEquals(1, found.size());
        ProxyHistoryEvent event = found.getFirst();
        assertEquals(databaseId, event.getConnectionId());
        assertEquals("203.0.113.9", event.getOrigin());
        var alert = SecurityAlertFactory.providerLog(event, "tienda");
        assertEquals("PROVIDER_LOG", alert.type());
        assertTrue(alert.toString().contains("Ya se ejecutó"), alert.toString());

        // El log nunca se guarda: ni en el historial ni en la carpeta de eventos.
        try (var files = Files.walk(EVENTS)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                assertFalse(Files.readString(file).contains("OR 1=1"), file.toString());
            }
        }
    }

    @Test
    void mysqlConnectionsUseTheMysqlParser() throws Exception {
        String key = logKey(token(), otherDatabaseId);
        web.perform(post("/api/v1/provider-logs/ingest/" + otherDatabaseId).header("X-API-Key", key)
                        .param("format", "mysql-audit").contentType("text/plain").content("x"))
                .andExpect(status().isOk());
        assertTrue(QUERY.get().contains("engine=mysql") && QUERY.get().contains("format=mysql-audit"), QUERY.get());
    }

    @Test
    void keysAreScopedAndChecked() throws Exception {
        String jwt = token();
        String key = logKey(jwt, databaseId);
        // Sin clave, clave falsa o de otra base: rechazado antes de llegar al agente.
        RECEIVED.set(null);
        web.perform(post("/api/v1/provider-logs/ingest/" + databaseId).contentType("text/plain").content("x"))
                .andExpect(status().isUnauthorized());
        web.perform(post("/api/v1/provider-logs/ingest/" + databaseId).header("X-API-Key", "dbl_" + "A".repeat(43))
                        .contentType("text/plain").content("x"))
                .andExpect(status().isUnauthorized());
        web.perform(post("/api/v1/provider-logs/ingest/" + otherDatabaseId).header("X-API-Key", key)
                        .contentType("text/plain").content("x"))
                .andExpect(status().isForbidden());
        web.perform(post("/api/v1/provider-logs/ingest/" + databaseId).header("X-API-Key", key)
                        .param("format", "otro").contentType("text/plain").content("x"))
                .andExpect(status().isBadRequest());
        assertNull(RECEIVED.get());
        // Una clave de logs no sirve para ejecutar consultas.
        web.perform(post("/api/v1/integration/query").header("X-API-Key", key).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("databaseId", databaseId, "query", "SELECT 1"))))
                .andExpect(status().isUnauthorized());
        // Listado para el dueño.
        web.perform(get("/api/v1/provider-logs/keys").param("databaseId", String.valueOf(databaseId))
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].prefijo").exists());
    }
}
