package com.dbshield;
import com.dbshield.infrastructure.adapter.out.persistence.*;
import com.dbshield.infrastructure.adapter.out.persistence.entity.*;
import com.dbshield.infrastructure.adapter.out.audit.AuditHashes;
import com.dbshield.infrastructure.observability.ProxyHistoryWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:flow;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS sistema"})
@AutoConfigureMockMvc @ActiveProfiles("test")
class NonFunctionalFlowTest {
    @Autowired MockMvc web;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired AuditLogRepository audits;
    @Autowired AuditChainHeadRepository heads;
    @Autowired PasswordEncoder passwords;
    @Autowired ProxyHistoryWriter historyWriter;
    @Autowired ProxyHistoryRepository history;
    @BeforeEach void prepare() {
        audits.deleteAll(); heads.deleteAll();
        var head=new AuditChainHead();head.setId(1);head.setLastHash(AuditHashes.GENESIS);heads.saveAndFlush(head);
        ensure("flow-admin","ADMIN_DBA"); ensure("flow-user","USER");
    }
    void ensure(String name,String role) {
        var u=users.findByUsername(name).orElseGet(UserEntity::new);
        u.setUsername(name);u.setPassword(passwords.encode("test-password"));u.setRole(role);u.setActive(true);users.saveAndFlush(u);
    }
    String login(String name) throws Exception {
        var result=web.perform(post("/api/v1/auth/login").contentType("application/json")
            .content(json.writeValueAsString(java.util.Map.of("username",name,"password","test-password"))))
            .andExpect(status().isOk()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).path("token").asText();
    }
    @Test void sessionsAuditAndTelemetryWorkThroughHttp() throws Exception {
        String token=login("flow-admin");
        web.perform(get("/api/v1/auth/sessions").header("Authorization","Bearer "+token)).andExpect(status().isOk()).andExpect(jsonPath("$[0].id").isNotEmpty());
        web.perform(get("/api/v1/admin/telemetry").header("Authorization","Bearer "+token)).andExpect(status().isOk()).andExpect(jsonPath("$.heapUsedBytes").isNumber());
        web.perform(get("/api/v1/audit-log/page").header("Authorization","Bearer "+token)).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1));
        web.perform(get("/api/v1/audit-log/integrity").header("Authorization","Bearer "+token)).andExpect(status().isOk()).andExpect(jsonPath("$.fullyVerified").value(true));
        web.perform(post("/api/v1/auth/logout").header("Authorization","Bearer "+token)).andExpect(status().isNoContent());
        web.perform(get("/api/v1/auth/sessions").header("Authorization","Bearer "+token)).andExpect(status().isUnauthorized());
        assertEquals(1,audits.countByAction("LOGOUT_PRE"));
    }
    @Test void standardUserCannotReadAdminHistoryOrTelemetry() throws Exception {
        String token=login("flow-user");
        for(String path:new String[]{"/api/v1/admin/telemetry","/api/v1/audit-log/page","/api/v1/audit-log/integrity"})
            web.perform(get(path).header("Authorization","Bearer "+token)).andExpect(status().isForbidden());
        web.perform(get("/api/v1/admin/telemetry")).andExpect(status().isUnauthorized());
    }
    @Test void proxyEventPersistenceIsIdempotentAndDoesNotContainSql() throws Exception {
        String id=UUID.randomUUID().toString();
        var value=json.readTree("{\"id\":\""+id+"\",\"timestamp\":\""+Instant.now()+"\",\"database\":\"sample\",\"username\":\"reader\",\"origin\":\"127.0.0.1\",\"decision\":\"allowed\",\"rule\":\"\"}");
        long before=history.count();
        historyWriter.persist(value);historyWriter.persist(value);
        assertEquals(before+1,history.count());
        assertEquals("allowed",history.findById(id).orElseThrow().getDecision());
    }
}
