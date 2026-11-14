package com.dbshield;

import com.dbshield.infrastructure.adapter.out.persistence.*;
import com.dbshield.infrastructure.adapter.out.persistence.entity.*;
import com.dbshield.infrastructure.adapter.out.audit.AuditHashes;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** El resumen de seguridad de los paneles usa cifras reales del historial del proxy. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:summary;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS sistema")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SecuritySummaryTest {
    @Autowired MockMvc web;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder passwords;
    @Autowired AuditLogRepository audits;
    @Autowired AuditChainHeadRepository heads;
    @Autowired ProxyHistoryRepository history;
    @Autowired DatabaseConnectionRepository connections;
    long connectionId;

    @BeforeEach void prepare() {
        audits.deleteAll(); heads.deleteAll(); history.deleteAll(); connections.deleteAll();
        var head = new AuditChainHead(); head.setId(1); head.setLastHash(AuditHashes.GENESIS); heads.saveAndFlush(head);
        for (String[] u : new String[][]{{"sum-admin", "ADMIN_DBA"}, {"sum-user", "USER"}}) {
            var user = users.findByUsername(u[0]).orElseGet(UserEntity::new);
            user.setUsername(u[0]); user.setPassword(passwords.encode("test-password")); user.setRole(u[1]); user.setActive(true);
            users.saveAndFlush(user);
        }
        var c = new DatabaseConnectionEntity();
        c.setOwner("sum-user"); c.setName("ventas"); c.setHost("db.local"); c.setPort(5432); c.setType("POSTGRES");
        c.setUsername("app"); c.setEncryptedPassword("x"); c.setProxyPort(15432);
        connectionId = connections.saveAndFlush(c).getId();
        var direct = new DatabaseConnectionEntity();
        direct.setOwner("sum-user"); direct.setName("rrhh"); direct.setHost("db.local"); direct.setPort(5432); direct.setType("POSTGRES");
        direct.setUsername("hr"); direct.setEncryptedPassword("x");
        connections.saveAndFlush(direct);
        event(connectionId, "allowed", "", Duration.ofMinutes(5));
        event(connectionId, "allowed", "", Duration.ofMinutes(4));
        event(connectionId, "blocked", "TAUTOLOGIA_OR", Duration.ofMinutes(3));
        event(connectionId, "blocked", "TAUTOLOGIA_OR", Duration.ofDays(3));
        event(null, "blocked", "OPERACION_NO_PERMITIDA", Duration.ofMinutes(1));
        event(null, "rrhh", "hr", "blocked", "ESCRITURA_SIN_FILTRO");
        event(null, "rrhh", "hr", "allowed", "");
    }

    void event(Long connection, String decision, String rule, Duration ago) {
        var e = new ProxyHistoryEvent();
        e.setId(UUID.randomUUID().toString()); e.setTimestamp(Instant.now().minus(ago)); e.setConnectionId(connection);
        e.setDatabaseName("ventas"); e.setDatabaseUser("app"); e.setOrigin("10.0.0.1"); e.setDecision(decision); e.setRule(rule);
        history.saveAndFlush(e);
    }

    void event(Long connection, String database, String user, String decision, String rule) {
        var e = new ProxyHistoryEvent();
        e.setId(UUID.randomUUID().toString()); e.setTimestamp(Instant.now()); e.setConnectionId(connection);
        e.setDatabaseName(database); e.setDatabaseUser(user); e.setOrigin("10.0.0.2"); e.setDecision(decision); e.setRule(rule);
        history.saveAndFlush(e);
    }

    String login(String name) throws Exception {
        var result = web.perform(post("/api/v1/auth/login").contentType("application/json")
                .content(json.writeValueAsString(Map.of("username", name, "password", "test-password")))).andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).path("token").asText();
    }

    @Test void adminReceivesRealCountsPerDecisionRuleAndConnection() throws Exception {
        web.perform(get("/api/v1/admin/security-summary").header("Authorization", "Bearer " + login("sum-admin")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowed").value(3))
                .andExpect(jsonPath("$.blocked").value(4))
                .andExpect(jsonPath("$.blocked24h").value(3))
                .andExpect(jsonPath("$.blockedByRule.TAUTOLOGIA_OR").value(2))
                .andExpect(jsonPath("$.blockedByRule.OPERACION_NO_PERMITIDA").value(1))
                .andExpect(jsonPath("$.connections[0].name").value("ventas"))
                .andExpect(jsonPath("$.connections[0].owner").value("sum-user"))
                .andExpect(jsonPath("$.connections[0].proxyEnabled").value(true))
                .andExpect(jsonPath("$.connections[0].allowed").value(2))
                .andExpect(jsonPath("$.connections[0].blocked").value(2))
                .andExpect(jsonPath("$.connections[1].name").value("rrhh"))
                .andExpect(jsonPath("$.connections[1].proxyEnabled").value(false))
                .andExpect(jsonPath("$.connections[1].allowed").value(1))
                .andExpect(jsonPath("$.connections[1].blocked").value(1))
                .andExpect(jsonPath("$.unassigned.blocked").value(1))
                .andExpect(jsonPath("$.unassigned.allowed").value(0));
    }

    @Test void standardUsersCannotReadTheGlobalSummary() throws Exception {
        web.perform(get("/api/v1/admin/security-summary").header("Authorization", "Bearer " + login("sum-user"))).andExpect(status().isForbidden());
        web.perform(get("/api/v1/admin/security-summary")).andExpect(status().isUnauthorized());
    }
}
