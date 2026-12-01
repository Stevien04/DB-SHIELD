package com.dbshield;

import com.dbshield.infrastructure.adapter.out.audit.AuditHashes;
import com.dbshield.infrastructure.adapter.out.persistence.AuditChainHeadRepository;
import com.dbshield.infrastructure.adapter.out.persistence.AuditLogRepository;
import com.dbshield.infrastructure.adapter.out.persistence.ProxyHistoryRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.AuditChainHead;
import com.dbshield.infrastructure.adapter.out.persistence.UserRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.UserEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * DB-Shield 2.0: alertas por evento. El agente deja un archivo, el backend lo importa sin
 * consultar cada rato (WatchService) y la web lo recibe al instante por SSE.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:realtimeflow;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS sistema"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RealtimeAlertsFlowTest {
    static final Path EVENTS;
    static {
        try { EVENTS = Files.createTempDirectory("dbshield-realtime-events"); }
        catch (Exception error) { throw new ExceptionInInitializerError(error); }
    }

    @DynamicPropertySource
    static void events(DynamicPropertyRegistry registry) {
        registry.add("DBSHIELD_PROXY_EVENTS_DIR", EVENTS::toString);
    }

    @Autowired MockMvc web;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder passwords;
    @Autowired ProxyHistoryRepository history;
    @Autowired AuditLogRepository audits;
    @Autowired AuditChainHeadRepository heads;

    @BeforeEach void prepare() {
        // El login queda auditado: la cadena de auditoría necesita su cabecera inicial.
        audits.deleteAll(); heads.deleteAll();
        var head = new AuditChainHead(); head.setId(1); head.setLastHash(AuditHashes.GENESIS); heads.saveAndFlush(head);
        ensure("rt-admin", "ADMIN_DBA");
        ensure("rt-user", "USER");
    }

    void ensure(String name, String role) {
        var user = users.findByUsername(name).orElseGet(UserEntity::new);
        user.setUsername(name); user.setPassword(passwords.encode("test-password")); user.setRole(role); user.setActive(true);
        users.saveAndFlush(user);
    }

    String login(String name) throws Exception {
        var result = web.perform(post("/api/v1/auth/login").contentType("application/json")
                        .content(json.writeValueAsString(Map.of("username", name, "password", "test-password"))))
                .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).path("token").asText();
    }

    String ticket(String user) throws Exception {
        var result = web.perform(post("/api/v1/alerts/stream-ticket").header("Authorization", "Bearer " + login(user)))
                .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).path("ticket").asText();
    }

    MvcResult openStream(String ticket) throws Exception {
        return web.perform(get("/api/v1/alerts/stream").param("ticket", ticket))
                .andExpect(request().asyncStarted()).andReturn();
    }

    /** Escribe un evento como lo hace el agente Rust: .tmp y luego renombrado a .json. */
    String writeAgentEvent(String decision, String rule) throws Exception {
        String id = UUID.randomUUID().toString();
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("id", id); event.put("database", "ventas"); event.put("username", "app_web");
        event.put("origin", "10.0.0.8"); event.put("rule", rule); event.put("decision", decision);
        event.put("timestamp", Instant.now().toString()); event.put("engine", "postgresql"); event.put("agent", "rust");
        event.put("appUser", "maria@empresa.com"); event.put("clientIp", "190.45.10.20"); event.put("appRoute", "/buscar");
        Path queue = Files.createDirectories(EVENTS.resolve("pending-history"));
        Path temp = queue.resolve(id + ".tmp");
        Files.writeString(temp, json.writeValueAsString(event));
        Files.move(temp, queue.resolve(id + ".json"));
        return id;
    }

    static void await(BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(50);
        }
        fail(message);
    }

    @Test void ticketIsRequiredSingleUseAndNeedsLogin() throws Exception {
        web.perform(post("/api/v1/alerts/stream-ticket")).andExpect(status().isUnauthorized());
        web.perform(get("/api/v1/alerts/stream").param("ticket", "inventado")).andExpect(status().isUnauthorized());
        String ticket = ticket("rt-user");
        openStream(ticket);
        web.perform(get("/api/v1/alerts/stream").param("ticket", ticket)).andExpect(status().isUnauthorized());
    }

    @Test void agentEventIsImportedByWatcherAndPushedToAdminWithoutSql() throws Exception {
        MvcResult admin = openStream(ticket("rt-admin"));
        MvcResult other = openStream(ticket("rt-user"));

        // Nadie llama a importPending(): el WatchService reacciona al archivo nuevo.
        String id = writeAgentEvent("blocked", "TAUTOLOGIA_OR");
        await(() -> history.existsById(id), "el evento no se importó por evento");

        var saved = history.findById(id).orElseThrow();
        assertEquals("postgresql", saved.getEngine());
        assertEquals("maria@empresa.com", saved.getAppUser());
        assertEquals("190.45.10.20", saved.getClientIp());
        assertEquals("/buscar", saved.getAppRoute());

        await(() -> content(admin).contains(id), "el admin no recibió la alerta SSE");
        String stream = content(admin);
        assertTrue(stream.contains("event:blocked"), stream);
        assertTrue(stream.contains("\"rule\":\"TAUTOLOGIA_OR\""), stream);
        assertTrue(stream.contains("\"appUser\":\"maria@empresa.com\""), stream);
        assertTrue(stream.contains("\"clientIp\":\"190.45.10.20\""), stream);
        assertFalse(stream.toUpperCase().contains("SELECT"), "nunca se envía SQL a la web");

        // Un usuario que no es dueño de la base no recibe el bloqueo.
        Thread.sleep(200);
        assertFalse(content(other).contains(id), content(other));
    }

    @Test void allowedDecisionsAreStoredButNotPushed() throws Exception {
        MvcResult admin = openStream(ticket("rt-admin"));
        String id = writeAgentEvent("allowed", "");
        await(() -> history.existsById(id), "el evento permitido no se importó");
        Thread.sleep(200);
        assertFalse(content(admin).contains(id));
    }

    @Test void massiveReadFromExtensionIsStoredWithActivityAndPushedAsDetection() throws Exception {
        MvcResult admin = openStream(ticket("rt-admin"));
        String id = UUID.randomUUID().toString();
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("id", id); event.put("database", "ventas"); event.put("username", "app");
        event.put("origin", "10.0.0.9"); event.put("rule", "LECTURA_MASIVA"); event.put("decision", "allowed");
        event.put("timestamp", Instant.now().toString()); event.put("engine", "postgresql"); event.put("agent", "pg-extension");
        event.put("operation", "SELECT"); event.put("tables", java.util.List.of("public.clientes", "public.pedidos"));
        event.put("rows", 25000); event.put("durationMs", 41.5);
        Path queue = Files.createDirectories(EVENTS.resolve("pending-history"));
        Path temp = queue.resolve(id + ".tmp");
        Files.writeString(temp, json.writeValueAsString(event));
        Files.move(temp, queue.resolve(id + ".json"));

        await(() -> history.existsById(id), "la actividad no se importó");
        var saved = history.findById(id).orElseThrow();
        assertEquals("SELECT", saved.getOperation());
        assertEquals("public.clientes,public.pedidos", saved.getTableNames());
        assertEquals(25000L, saved.getRowCount());
        assertEquals(41.5, saved.getDurationMs());

        // No se bloqueó (ya se ejecutó), pero sí se avisa al instante.
        await(() -> content(admin).contains(id), "la lectura masiva no llegó por SSE");
        String stream = content(admin);
        assertTrue(stream.contains("\"decision\":\"allowed\""), stream);
        assertTrue(stream.contains("\"rule\":\"LECTURA_MASIVA\""), stream);
        assertTrue(stream.contains("\"rows\":25000"), stream);
    }

    static String content(MvcResult result) {
        try { return result.getResponse().getContentAsString(); }
        catch (Exception error) { throw new IllegalStateException(error); }
    }
}
