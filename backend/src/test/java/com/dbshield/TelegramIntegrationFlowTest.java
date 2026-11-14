package com.dbshield;

import com.dbshield.infrastructure.adapter.out.persistence.AuditChainHeadRepository;
import com.dbshield.infrastructure.adapter.out.persistence.AuditLogRepository;
import com.dbshield.infrastructure.adapter.out.persistence.UserRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.AuditChainHead;
import com.dbshield.infrastructure.adapter.out.persistence.entity.UserEntity;
import com.dbshield.infrastructure.adapter.out.audit.AuditHashes;
import com.dbshield.infrastructure.adapter.out.telegram.FakeTelegramApi;
import com.dbshield.infrastructure.observability.ProxyHistoryImporter;
import com.fasterxml.jackson.databind.ObjectMapper;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Flujo completo de la integración: eventos reales de DB-Shield (login atacado,
 * consulta bloqueada por el proxy, botón de prueba) llegan a una Bot API de Telegram simulada.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:telegramflow;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS sistema",
        "dbshield.telegram.enabled=true",
        "dbshield.telegram.bot-token=999:FLOW-TEST",
        "dbshield.telegram.chat-id=424242",
        "dbshield.telegram.cooldown-seconds=0",
        "dbshield.telegram.commands-enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TelegramIntegrationFlowTest {
    static final FakeTelegramApi TELEGRAM;
    static final Path EVENTS;
    static {
        try {
            TELEGRAM = new FakeTelegramApi();
            EVENTS = Files.createTempDirectory("dbshield-telegram-events");
        } catch (Exception error) { throw new ExceptionInInitializerError(error); }
    }

    @DynamicPropertySource
    static void telegram(DynamicPropertyRegistry registry) {
        registry.add("dbshield.telegram.api-base-url", TELEGRAM::baseUrl);
        registry.add("DBSHIELD_PROXY_EVENTS_DIR", EVENTS::toString);
    }

    @AfterAll static void close() { TELEGRAM.close(); }

    @Autowired MockMvc web;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired AuditLogRepository audits;
    @Autowired AuditChainHeadRepository heads;
    @Autowired PasswordEncoder passwords;
    @Autowired ProxyHistoryImporter importer;
    @Autowired io.micrometer.core.instrument.MeterRegistry metrics;

    @BeforeEach void prepare() {
        audits.deleteAll(); heads.deleteAll();
        var head = new AuditChainHead(); head.setId(1); head.setLastHash(AuditHashes.GENESIS); heads.saveAndFlush(head);
        ensure("tg-admin", "ADMIN_DBA"); ensure("tg-user", "USER");
        TELEGRAM.reset();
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

    @Test void sqlInjectionInLoginSendsCriticalAlert() throws Exception {
        web.perform(post("/api/v1/auth/login").contentType("application/json")
                        .content(json.writeValueAsString(Map.of("username", "admin' OR 1=1 --", "password", "x"))))
                .andExpect(status().isNotAcceptable());
        var call = TELEGRAM.awaitMessage(t -> t.contains("inyección SQL en el login"), Duration.ofSeconds(5));
        String text = call.body().path("text").asText();
        assertEquals("424242", call.body().path("chat_id").asText());
        assertTrue(text.contains("CRÍTICA"), text);
        assertTrue(text.contains("admin' OR 1=1"), text);
        assertFalse(text.contains("password"), "nunca se envían contraseñas");
    }

    @Test void proxyBlockedQueryIsPersistedAndAlertedOnce() throws Exception {
        String id = UUID.randomUUID().toString();
        Path queue = Files.createDirectories(EVENTS.resolve("pending-history"));
        String event = json.writeValueAsString(Map.of("id", id, "database", "ventas", "username", "app_web",
                "origin", "10.0.0.8", "rule", "TAUTOLOGIA_OR", "decision", "blocked",
                "timestamp", Instant.now().toString()));
        Files.writeString(queue.resolve(id + ".json"), event);
        Files.writeString(queue.resolve(UUID.randomUUID() + ".json"), json.writeValueAsString(Map.of(
                "id", UUID.randomUUID().toString(), "database", "ventas", "username", "app_web", "origin", "10.0.0.8",
                "rule", "", "decision", "allowed", "timestamp", Instant.now().toString())));
        importer.importPending();

        var call = TELEGRAM.awaitMessage(t -> t.contains("Consulta bloqueada por el proxy"), Duration.ofSeconds(5));
        String text = call.body().path("text").asText();
        assertTrue(text.contains("<b>Base de datos:</b> ventas"), text);
        assertTrue(text.contains("<b>Usuario de BD:</b> app_web"), text);
        assertTrue(text.contains("OR 1=1"), text);
        assertTrue(text.contains("NO llegó a la base de datos"), text);

        // Reimportar el mismo evento (reintento) no duplica la alerta; lo permitido no alerta.
        Files.writeString(queue.resolve(id + ".json"), event);
        importer.importPending();
        Thread.sleep(300);
        assertEquals(1, TELEGRAM.messages().size());
    }

    @Test void adminSeesStatusAndCanSendTestMessage() throws Exception {
        String token = login("tg-admin");
        web.perform(get("/api/v1/admin/integrations/telegram").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.chat").value("****4242"))
                .andExpect(jsonPath("$.reason").doesNotExist());
        web.perform(post("/api/v1/admin/integrations/telegram/test").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sent").value(true));
        String text = TELEGRAM.messages().get(0).body().path("text").asText();
        assertTrue(text.contains("Prueba de integración") && text.contains("tg-admin"), text);
        assertEquals(1, audits.countByAction("TELEGRAM_TEST_PRE"));
    }

    @Test void telegramFailureIsReportedToTheAdmin() throws Exception {
        String token = login("tg-admin");
        TELEGRAM.enqueue(400, "{\"ok\":false,\"error_code\":400,\"description\":\"Bad Request: chat not found\"}");
        web.perform(post("/api/v1/admin/integrations/telegram/test").header("Authorization", "Bearer " + token))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.sent").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("TELEGRAM_CHAT_ID")));
    }

    @Test void onlyAdminsCanUseTheIntegrationEndpoints() throws Exception {
        String token = login("tg-user");
        web.perform(get("/api/v1/admin/integrations/telegram").header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
        web.perform(post("/api/v1/admin/integrations/telegram/test").header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
        web.perform(get("/api/v1/admin/integrations/telegram")).andExpect(status().isUnauthorized());
        assertTrue(TELEGRAM.messages().isEmpty());
    }

    @Test void telegramMetricIsExposedForPrometheus() throws Exception {
        web.perform(post("/api/v1/admin/integrations/telegram/test").header("Authorization", "Bearer " + login("tg-admin")))
                .andExpect(status().isOk());
        double sent = metrics.get("dbshield.telegram.alerts").tag("result", "sent").counter().count();
        assertTrue(sent >= 1, "el contador dbshield_telegram_alerts_total{result=sent} debe aumentar");
    }
}
