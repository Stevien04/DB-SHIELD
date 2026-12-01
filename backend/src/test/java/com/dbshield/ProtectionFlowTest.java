package com.dbshield;

import com.dbshield.infrastructure.adapter.out.audit.AuditHashes;
import com.dbshield.infrastructure.adapter.out.persistence.*;
import com.dbshield.infrastructure.adapter.out.persistence.entity.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Página Protección: DB-Shield dentro del motor del usuario (extensión o plugin) por base. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:protection;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS sistema"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ProtectionFlowTest {
    @Autowired MockMvc web;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder passwords;
    @Autowired DatabaseConnectionRepository connections;
    @Autowired CustomerAgentRepository agents;
    @Autowired ProxyHistoryRepository history;
    @Autowired AuditLogRepository audits;
    @Autowired AuditChainHeadRepository heads;

    @BeforeEach
    void prepare() {
        audits.deleteAll();
        heads.deleteAll();
        var head = new AuditChainHead();
        head.setId(1);
        head.setLastHash(AuditHashes.GENESIS);
        heads.saveAndFlush(head);
        var user = users.findByUsername("duena").orElseGet(UserEntity::new);
        user.setUsername("duena");
        user.setPassword(passwords.encode("test-password"));
        user.setRole("USER");
        user.setActive(true);
        users.saveAndFlush(user);
    }

    long database(String type) {
        var db = new DatabaseConnectionEntity();
        db.setOwner("duena");
        db.setName("base" + UUID.randomUUID().toString().substring(0, 6));
        db.setHost("10.0.1.5");
        db.setPort("MYSQL".equals(type) ? 3306 : 5432);
        db.setType(type);
        db.setUsername("app");
        db.setEncryptedPassword("x");
        return connections.saveAndFlush(db).getId();
    }

    String jwt() throws Exception {
        var result = web.perform(post("/api/v1/auth/login").contentType("application/json")
                .content("{\"username\":\"duena\",\"password\":\"test-password\"}")).andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).path("token").asText();
    }

    JsonNode call(RequestBuilder request, int expected) throws Exception {
        String body = web.perform(request).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return body.isBlank() ? null : json.readTree(body);
    }

    JsonNode row(JsonNode overview, long id) {
        for (JsonNode row : overview) if (row.path("id").asLong() == id) return row;
        throw new AssertionError("sin fila " + id);
    }

    @Test
    void engineProtectionLifecycle() throws Exception {
        String token = jwt();
        long pg = database("POSTGRES");
        long my = database("MYSQL");

        JsonNode overview = call(get("/api/v1/protection").header("Authorization", "Bearer " + token), 200);
        assertEquals("NONE", row(overview, pg).path("mode").asText());
        assertEquals("mysql", row(overview, my).path("engine").asText());

        // "Instalar DB-Shield en mi motor": clave para esa base (sin SSL: no lo necesita).
        JsonNode enabled = call(post("/api/v1/protection/" + pg + "/engine").header("Authorization", "Bearer " + token), 200);
        String key = enabled.path("key").asText();
        assertEquals("POSTGRES_EXT", enabled.path("kind").asText());
        assertTrue(key.startsWith("dba_"));
        assertEquals("MYSQL_PLUGIN", call(post("/api/v1/protection/" + my + "/engine").header("Authorization", "Bearer " + token), 200).path("kind").asText());

        // La extensión pregunta qué base protege: una, sin rutas.
        JsonNode config = call(get("/api/v1/agents/uplink/config").header("X-Agent-Key", key), 200);
        assertEquals(pg, config.path("connections").get(0).path("id").asLong());
        assertEquals(0, config.path("routes").size());
        assertEquals("POSTGRES_EXT", config.path("kind").asText());

        // Latido y bloqueos que envía la extensión (con la conexión que le dio config).
        call(post("/api/v1/agents/uplink/heartbeat").header("X-Agent-Key", key).contentType("application/json")
                .content("{\"version\":\"2.0.0\",\"kind\":\"pg-extension\",\"serverVersion\":\"PostgreSQL 16.4\",\"mode\":\"block\",\"pendingEvents\":0}"), 200);
        var blocked = Map.of("id", UUID.randomUUID().toString(), "database", "ventas", "username", "app", "origin", "10.0.1.30",
                "rule", "TAUTOLOGIA_OR", "decision", "blocked", "engine", "postgresql", "agent", "pg-extension",
                "connectionId", pg, "timestamp", Instant.now().toString());
        JsonNode answer = call(post("/api/v1/agents/uplink/events").header("X-Agent-Key", key).contentType("application/json")
                .content(json.writeValueAsString(Map.of("events", List.of(blocked)))), 200);
        assertEquals(1, answer.path("accepted").size());
        // La clave de esta base no puede reportar la otra.
        var foreign = new java.util.HashMap<>(blocked);
        foreign.put("id", UUID.randomUUID().toString());
        foreign.put("connectionId", my);
        assertEquals(1, call(post("/api/v1/agents/uplink/events").header("X-Agent-Key", key).contentType("application/json")
                .content(json.writeValueAsString(Map.of("events", List.of(foreign)))), 200).path("rejected").size());

        overview = call(get("/api/v1/protection").header("Authorization", "Bearer " + token), 200);
        JsonNode pgRow = row(overview, pg);
        assertEquals("ENGINE", pgRow.path("mode").asText());
        assertTrue(pgRow.path("link").path("online").asBoolean());
        assertEquals("PostgreSQL 16.4", pgRow.path("link").path("details").path("serverVersion").asText());
        assertEquals(1, pgRow.path("blockedToday").asInt());
        assertEquals("TAUTOLOGIA_OR", pgRow.path("lastAlert").path("rule").asText());
        assertEquals("ENGINE", row(overview, my).path("mode").asText());
        assertFalse(row(overview, my).path("link").path("online").asBoolean(), "sin latido aún");

        // El listado de agentes incluye los del motor (sin puerto) sin fallar.
        JsonNode listed = call(get("/api/v1/agents").header("Authorization", "Bearer " + token), 200);
        assertTrue(listed.toString().contains("POSTGRES_EXT"), listed.toString());
        // Una clave de motor no sirve para asignarle bases como si fuera un agente de red.
        long agentId = pgRow.path("link").path("agentId").asLong();
        call(put("/api/v1/agents/" + agentId + "/connections/" + my).header("Authorization", "Bearer " + token), 400);

        // Regenerar la clave: la anterior deja de servir.
        String newKey = call(post("/api/v1/protection/" + pg + "/engine").header("Authorization", "Bearer " + token), 200).path("key").asText();
        assertNotEquals(key, newKey);
        call(get("/api/v1/agents/uplink/config").header("X-Agent-Key", key), 401);
        call(get("/api/v1/agents/uplink/config").header("X-Agent-Key", newKey), 200);

        // Quitar la protección: clave revocada y base en NONE.
        call(delete("/api/v1/protection/" + pg).header("Authorization", "Bearer " + token), 200);
        call(get("/api/v1/agents/uplink/config").header("X-Agent-Key", newKey), 401);
        assertEquals("NONE", row(call(get("/api/v1/protection").header("Authorization", "Bearer " + token), 200), pg).path("mode").asText());
    }

    @Test
    void onlyTheOwnerSeesAndManages() throws Exception {
        long pg = database("POSTGRES");
        var other = users.findByUsername("intruso").orElseGet(UserEntity::new);
        other.setUsername("intruso");
        other.setPassword(passwords.encode("test-password"));
        other.setRole("USER");
        other.setActive(true);
        users.saveAndFlush(other);
        String intruder = json.readTree(web.perform(post("/api/v1/auth/login").contentType("application/json")
                .content("{\"username\":\"intruso\",\"password\":\"test-password\"}")).andReturn().getResponse().getContentAsString()).path("token").asText();
        JsonNode overview = call(get("/api/v1/protection").header("Authorization", "Bearer " + intruder), 200);
        for (JsonNode row : overview) assertNotEquals(pg, row.path("id").asLong());
        call(post("/api/v1/protection/" + pg + "/engine").header("Authorization", "Bearer " + intruder), 403);
        call(get("/api/v1/protection"), 401);
    }
}
