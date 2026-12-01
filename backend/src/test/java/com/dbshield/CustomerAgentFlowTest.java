package com.dbshield;

import com.dbshield.infrastructure.adapter.out.audit.AuditHashes;
import com.dbshield.infrastructure.adapter.out.persistence.*;
import com.dbshield.infrastructure.adapter.out.persistence.entity.*;
import com.dbshield.infrastructure.service.CustomerAgentService;
import com.dbshield.infrastructure.service.ProxyRouteService;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Paso 10: agente en la nube del cliente (clave, asignación, rutas, eventos, latido, caída). */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:customeragents;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS sistema"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CustomerAgentFlowTest {
    @Autowired MockMvc web;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder passwords;
    @Autowired DatabaseConnectionRepository connections;
    @Autowired CustomerAgentRepository agents;
    @Autowired ProxyHistoryRepository history;
    @Autowired CustomerAgentService service;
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
        user("acme");
        user("otra");
    }

    void user(String name) {
        var user = users.findByUsername(name).orElseGet(UserEntity::new);
        user.setUsername(name);
        user.setPassword(passwords.encode("test-password"));
        user.setRole("USER");
        user.setActive(true);
        users.saveAndFlush(user);
    }

    long database(String owner, boolean ssl) {
        var db = new DatabaseConnectionEntity();
        db.setOwner(owner);
        db.setName("ventas" + UUID.randomUUID().toString().substring(0, 6));
        db.setHost("10.20.0.15");
        db.setPort(5432);
        db.setType("POSTGRES");
        db.setUsername("app");
        db.setEncryptedPassword("x");
        db.setSslEnabled(ssl);
        db.setSslCaPem("-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n");
        db.setProxyPort(ssl ? 15400 + (int) (Math.random() * 30) : null);
        return connections.saveAndFlush(db).getId();
    }

    String jwt(String name) throws Exception {
        var result = web.perform(post("/api/v1/auth/login").contentType("application/json")
                        .content(json.writeValueAsString(Map.of("username", name, "password", "test-password"))))
                .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).path("token").asText();
    }

    JsonNode call(org.springframework.test.web.servlet.RequestBuilder request, int expected) throws Exception {
        var result = web.perform(request).andExpect(status().is(expected)).andReturn();
        String body = result.getResponse().getContentAsString();
        return body.isBlank() ? null : json.readTree(body);
    }

    Map<String, Object> event(long connection, String rule) {
        return Map.of("id", UUID.randomUUID().toString(), "database", "ventas", "username", "app", "origin", "10.20.0.30",
                "rule", rule, "decision", rule.isEmpty() ? "allowed" : "blocked", "engine", "postgresql",
                "connectionId", connection, "timestamp", Instant.now().toString(), "agent", "rust");
    }

    @Test
    void fullFlow() throws Exception {
        String token = jwt("acme");
        long db = database("acme", true);
        long other = database("otra", true);
        long noSsl = database("acme", false);

        JsonNode created = call(post("/api/v1/agents").header("Authorization", "Bearer " + token)
                .contentType("application/json").content("{\"name\":\"VPC producción\"}"), 200);
        String key = created.path("key").asText();
        long agentId = created.path("id").asLong();
        assertTrue(key.matches("dba_[A-Za-z0-9_-]{43}"));

        // Sin bases asignadas, el agente recibe cero rutas.
        assertEquals(0, call(get("/api/v1/agents/uplink/config").header("X-Agent-Key", key), 200).path("routes").size());

        // Asignar: puerto reservado y la base deja el agente del VPS.
        JsonNode assigned = call(put("/api/v1/agents/" + agentId + "/connections/" + db).header("Authorization", "Bearer " + token), 200);
        assertEquals(15432, assigned.path("port").asInt());
        assertNull(connections.findById(db).orElseThrow().getProxyPort());
        call(put("/api/v1/agents/" + agentId + "/connections/" + noSsl).header("Authorization", "Bearer " + token), 400);
        call(put("/api/v1/agents/" + agentId + "/connections/" + other).header("Authorization", "Bearer " + token), 403);

        JsonNode routes = call(get("/api/v1/agents/uplink/config").header("X-Agent-Key", key), 200).path("routes");
        assertEquals(1, routes.size());
        assertEquals(db, routes.get(0).path("id").asLong());
        assertEquals(15432, routes.get(0).path("listenPort").asInt());
        assertEquals("10.20.0.15", routes.get(0).path("targetHost").asText());
        assertEquals(ProxyRouteService.revision(connections.findById(db).orElseThrow()), routes.get(0).path("revision").asText());

        // Eventos: los de su base se guardan (y alertan); los de otra base se rechazan.
        var mine = event(db, "TAUTOLOGIA_OR");
        var foreign = event(other, "UNION_NO_PERMITIDO");
        var allowed = event(db, "");
        JsonNode answer = call(post("/api/v1/agents/uplink/events").header("X-Agent-Key", key).contentType("application/json")
                .content(json.writeValueAsString(Map.of("events", List.of(mine, foreign, allowed)))), 200);
        assertEquals(List.of(mine.get("id"), allowed.get("id")), json.convertValue(answer.path("accepted"), List.class));
        assertEquals(List.of(foreign.get("id")), json.convertValue(answer.path("rejected"), List.class));
        assertTrue(history.existsById((String) mine.get("id")));
        assertFalse(history.existsById((String) foreign.get("id")));
        // Reintento del mismo lote: idempotente.
        answer = call(post("/api/v1/agents/uplink/events").header("X-Agent-Key", key).contentType("application/json")
                .content(json.writeValueAsString(Map.of("events", List.of(mine)))), 200);
        assertEquals(1, answer.path("accepted").size());

        // Latido y listado para el dueño.
        call(post("/api/v1/agents/uplink/heartbeat").header("X-Agent-Key", key).contentType("application/json")
                .content("{\"version\":\"2.0.0\",\"routes\":{},\"pendingEvents\":0}"), 200);
        JsonNode list = call(get("/api/v1/agents").header("Authorization", "Bearer " + token), 200);
        assertTrue(list.get(0).path("online").asBoolean());
        assertEquals("2.0.0", list.get(0).path("version").asText());
        assertEquals(1, list.get(0).path("connections").size());
        // Otro usuario no ve ni gestiona el agente.
        assertEquals(0, call(get("/api/v1/agents").header("Authorization", "Bearer " + jwt("otra")), 200).size());
        call(delete("/api/v1/agents/" + agentId).header("Authorization", "Bearer " + jwt("otra")), 404);

        // Caída: un aviso, una sola vez.
        var agent = agents.findById(agentId).orElseThrow();
        agent.setLastHeartbeat(Instant.now().minusSeconds(600));
        agents.saveAndFlush(agent);
        service.checkOffline();
        assertTrue(agents.findById(agentId).orElseThrow().isOfflineAlerted());
        call(post("/api/v1/agents/uplink/heartbeat").header("X-Agent-Key", key).contentType("application/json").content("{}"), 200);
        assertFalse(agents.findById(agentId).orElseThrow().isOfflineAlerted());

        // Revocar: la clave deja de servir y la base queda libre.
        call(delete("/api/v1/agents/" + agentId).header("Authorization", "Bearer " + token), 200);
        call(get("/api/v1/agents/uplink/config").header("X-Agent-Key", key), 401);
        assertNull(connections.findById(db).orElseThrow().getAgentId());
    }

    @Test
    void badKeysAndDeactivatedOwners() throws Exception {
        call(get("/api/v1/agents/uplink/config"), 401);
        call(get("/api/v1/agents/uplink/config").header("X-Agent-Key", "dba_" + "x".repeat(43)), 401);
        call(post("/api/v1/agents/uplink/events").header("X-Agent-Key", "nada").contentType("application/json").content("{\"events\":[]}"), 401);
        String key = (String) service.create("acme", "temporal").get("key");
        call(get("/api/v1/agents/uplink/config").header("X-Agent-Key", key), 200);
        var owner = users.findByUsername("acme").orElseThrow();
        owner.setActive(false);
        users.saveAndFlush(owner);
        try {
            call(get("/api/v1/agents/uplink/config").header("X-Agent-Key", key), 401);
        } finally {
            owner.setActive(true);
            users.saveAndFlush(owner);
        }
        // Los endpoints de gestión siguen pidiendo sesión.
        call(get("/api/v1/agents"), 401);
    }
}
