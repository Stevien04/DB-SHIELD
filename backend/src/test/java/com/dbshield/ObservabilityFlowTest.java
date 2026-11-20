package com.dbshield;

import com.dbshield.infrastructure.adapter.out.audit.AuditHashes;
import com.dbshield.infrastructure.adapter.out.persistence.*;
import com.dbshield.infrastructure.adapter.out.persistence.entity.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Features no funcionales: caché con TTL, logs con correlación, telemetría e historial de sesiones. */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:observability;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS sistema"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class ObservabilityFlowTest {
    @Autowired MockMvc web;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired AuditLogRepository audits;
    @Autowired AuditChainHeadRepository heads;
    @Autowired PasswordEncoder passwords;

    @BeforeEach void prepare() {
        audits.deleteAll(); heads.deleteAll();
        var head = new AuditChainHead(); head.setId(1); head.setLastHash(AuditHashes.GENESIS); heads.saveAndFlush(head);
        ensure("obs-admin", "ADMIN_DBA"); ensure("obs-user", "USER");
    }
    void ensure(String name, String role) {
        var u = users.findByUsername(name).orElseGet(UserEntity::new);
        u.setUsername(name); u.setPassword(passwords.encode("test-password")); u.setRole(role); u.setActive(true); users.saveAndFlush(u);
    }
    String login(String name) throws Exception {
        var result = web.perform(post("/api/v1/auth/login").contentType("application/json")
                .content(json.writeValueAsString(Map.of("username", name, "password", "test-password"))))
                .andExpect(status().isOk()).andReturn();
        return "Bearer " + json.readTree(result.getResponse().getContentAsString()).path("token").asText();
    }
    JsonNode getJson(String path, String token) throws Exception {
        return json.readTree(web.perform(get(path).header("Authorization", token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }
    JsonNode auditCache(String token) throws Exception {
        for (JsonNode c : getJson("/api/v1/admin/observability/cache", token).path("caches"))
            if (c.path("name").asText().equals("audit-summary")) return c;
        fail("La caché audit-summary no está registrada");
        return null;
    }

    @Test void cacheServesRepeatedReadsAndCanBeEvicted() throws Exception {
        String token = login("obs-admin");
        web.perform(delete("/api/v1/admin/observability/cache/audit-summary").header("Authorization", token)).andExpect(status().isNoContent());
        long reads0 = getJson("/api/v1/admin/observability/cache", token).path("auditSummaryDatabaseReads").asLong();
        long hits0 = auditCache(token).path("hits").asLong();

        long first = getJson("/api/v1/audit-log/summary", token).path("calculatedAtEpochMs").asLong();
        long second = getJson("/api/v1/audit-log/summary", token).path("calculatedAtEpochMs").asLong();
        assertEquals(first, second, "La segunda lectura debe venir de la caché");

        JsonNode state = getJson("/api/v1/admin/observability/cache", token);
        assertEquals(reads0 + 1, state.path("auditSummaryDatabaseReads").asLong());
        assertTrue(auditCache(token).path("hits").asLong() >= hits0 + 1);
        assertEquals(30, state.path("ttlSeconds").asInt());

        web.perform(delete("/api/v1/admin/observability/cache/audit-summary").header("Authorization", token)).andExpect(status().isNoContent());
        getJson("/api/v1/audit-log/summary", token);
        assertEquals(reads0 + 2, getJson("/api/v1/admin/observability/cache", token).path("auditSummaryDatabaseReads").asLong());
        assertEquals(2, audits.countByAction("CACHE_EVICT_PRE"));
        web.perform(delete("/api/v1/admin/observability/cache/no-existe").header("Authorization", token)).andExpect(status().isNotFound());
    }

    @Test void requestsAreLoggedWithCorrelationIdAndUser() throws Exception {
        String token = login("obs-admin");
        String requestId = "test-correlation-12345";
        web.perform(get("/api/v1/auth/sessions").header("Authorization", token).header("X-Request-Id", requestId))
                .andExpect(status().isOk()).andExpect(header().string("X-Request-Id", requestId));
        web.perform(get("/api/v1/auth/sessions").header("Authorization", token))
                .andExpect(header().exists("X-Request-Id"));

        JsonNode logs = getJson("/api/v1/admin/observability/logs?q=" + requestId, token);
        assertTrue(logs.path("entries").size() >= 1);
        JsonNode line = logs.path("entries").get(0);
        assertEquals(requestId, line.path("requestId").asText());
        assertEquals("obs-admin", line.path("user").asText());
        assertTrue(line.path("message").asText().contains("GET /api/v1/auth/sessions -> 200"));
        assertFalse(line.path("message").asText().contains("Bearer"), "El token nunca se escribe en logs");
        assertTrue(logs.path("countsByLevel").path("INFO").asLong() > 0);

        web.perform(get("/api/v1/admin/observability/logs?limit=0").header("Authorization", token)).andExpect(status().isBadRequest());
    }

    @Test void telemetryIncludesRuntimeHttpAndLogMetrics() throws Exception {
        String token = login("obs-admin");
        JsonNode t = getJson("/api/v1/admin/telemetry", token);
        assertTrue(t.path("liveThreads").asInt() > 0);
        assertTrue(t.path("availableProcessors").asInt() > 0);
        assertTrue(t.path("httpRequests").asLong() >= 1);
        assertTrue(t.path("logsByLevel").has("ERROR"));
        assertTrue(t.has("httpServerErrors"));
    }

    @Test void sessionHistoryShowsOnlyOwnAccessEvents() throws Exception {
        String admin = login("obs-admin");
        login("obs-user");
        JsonNode history = getJson("/api/v1/auth/sessions/history", admin);
        assertEquals(1, history.size());
        assertEquals("LOGIN", history.get(0).path("action").asText());
        web.perform(post("/api/v1/auth/login").contentType("application/json")
                .content(json.writeValueAsString(Map.of("username", "obs-admin", "password", "incorrecta"))))
                .andExpect(status().isUnauthorized());
        assertEquals("LOGIN_FAILED", getJson("/api/v1/auth/sessions/history", admin).get(0).path("action").asText());
    }

    @Test void standardUserCannotReadLogsOrCache() throws Exception {
        String token = login("obs-user");
        for (String path : new String[]{"/api/v1/admin/observability/logs", "/api/v1/admin/observability/cache"})
            web.perform(get(path).header("Authorization", token)).andExpect(status().isForbidden());
        web.perform(delete("/api/v1/admin/observability/cache/audit-summary").header("Authorization", token)).andExpect(status().isForbidden());
        web.perform(get("/api/v1/admin/observability/logs")).andExpect(status().isUnauthorized());
    }
}
