package com.dbshield.infrastructure.adapter.out.telegram;

import com.dbshield.domain.model.SecurityAlert;
import com.dbshield.infrastructure.adapter.out.persistence.AuditLogRepository;
import com.dbshield.infrastructure.adapter.out.persistence.ProxyHistoryRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.ProxyHistoryEvent;
import com.dbshield.infrastructure.observability.SecurityAlertFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.*;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TelegramAlertAdapterTest {
    static final String TOKEN = "123456:TEST-TOKEN-secreto";
    static final String CHAT = "987654321";

    FakeTelegramApi api;
    ObjectMapper json = new ObjectMapper();
    SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    MutableClock clock = new MutableClock(Instant.parse("2026-11-12T15:00:00Z"));
    List<Long> sleeps = new ArrayList<>();
    TelegramAlertAdapter adapter;

    @BeforeEach void start() throws Exception { api = new FakeTelegramApi(); }
    @AfterEach void stop() { if (adapter != null) adapter.destroy(); api.close(); }

    TelegramSettings settings(String token, String chat) {
        return new TelegramSettings(true, token, chat, api.baseUrl(), 60, true, "America/Lima");
    }

    TelegramClient client(TelegramSettings settings) {
        return new TelegramClient(settings, json, HttpClient.newHttpClient(), sleeps::add);
    }

    TelegramAlertAdapter adapter(TelegramSettings settings) {
        adapter = new TelegramAlertAdapter(settings, client(settings), metrics, clock);
        return adapter;
    }

    SecurityAlert alert(String key) {
        return SecurityAlert.builder("PROXY_BLOCKED", SecurityAlert.Severity.CRITICAL, "Consulta bloqueada")
                .detail("Regla", "TAUTOLOGIA_OR").dedupKey(key).occurredAt(clock.instant()).build();
    }

    double metric(String result) {
        return metrics.get("dbshield.telegram.alerts").tag("result", result).counter().count();
    }

    @Test void sendsHtmlMessageToConfiguredChatThroughBotApi() throws Exception {
        adapter(settings(TOKEN, CHAT)).notify(alert("a"));
        var call = api.awaitMessage(t -> t.contains("Consulta bloqueada"), Duration.ofSeconds(5));
        assertEquals("/bot" + TOKEN + "/sendMessage", call.path());
        assertEquals(CHAT, call.body().path("chat_id").asText());
        assertEquals("HTML", call.body().path("parse_mode").asText());
        String text = call.body().path("text").asText();
        assertTrue(text.contains("<b>Regla:</b> TAUTOLOGIA_OR"), text);
        assertTrue(text.contains("12/11/2026 10:00:00 (Tacna, Perú)"), text);
        awaitMetric("sent", 1);
    }

    @Test void repeatedAlertsAreGroupedDuringCooldownAndReportedInNextMessage() throws Exception {
        adapter(settings(TOKEN, CHAT));
        adapter.notify(alert("same"));
        adapter.notify(alert("same"));
        adapter.notify(alert("same"));
        adapter.notify(alert("other"));
        awaitMetric("sent", 2);
        assertEquals(2, metric("grouped"));
        clock.advance(Duration.ofSeconds(61));
        adapter.notify(alert("same"));
        api.awaitMessage(t -> t.contains("+2 eventos similares agrupados"), Duration.ofSeconds(5));
        assertEquals(3, api.messages().size());
    }

    @Test void retriesWhenTelegramAsksToWait() throws Exception {
        api.enqueue(429, "{\"ok\":false,\"error_code\":429,\"description\":\"Too Many Requests\",\"parameters\":{\"retry_after\":3}}");
        adapter(settings(TOKEN, CHAT)).sendTest("admin");
        assertEquals(2, api.messages().size());
        assertEquals(List.of(3000L), sleeps);
        assertEquals(1L, adapter.status().get("sent"));
    }

    @Test void invalidTokenFailsWithClearMessageAndNeverLeaksTheToken() {
        api.enqueue(401, "{\"ok\":false,\"error_code\":401,\"description\":\"Unauthorized\"}");
        var error = assertThrows(TelegramClient.TelegramException.class, () -> adapter(settings(TOKEN, CHAT)).sendTest("admin"));
        assertTrue(error.getMessage().contains("TELEGRAM_BOT_TOKEN"), error.getMessage());
        assertFalse(error.getMessage().contains(TOKEN));
        assertEquals(1, api.messages().size(), "un 401 no se reintenta");
        assertEquals(1L, adapter.status().get("failed"));
        assertNotNull(adapter.status().get("lastError"));
    }

    @Test void unreachableTelegramIsReportedWithoutBreakingTheCaller() throws Exception {
        TelegramSettings dead = new TelegramSettings(true, TOKEN, CHAT, "http://127.0.0.1:1", 60, true, "UTC");
        adapter = new TelegramAlertAdapter(dead, client(dead), metrics, clock);
        assertDoesNotThrow(() -> adapter.notify(alert("x")));
        awaitMetric("failed", 1);
        assertEquals(TelegramClient.MAX_ATTEMPTS - 1, sleeps.size());
    }

    @Test void disabledWithoutTokenOrChatAndDoesNotCallTelegram() {
        TelegramSettings noToken = settings("", CHAT);
        assertFalse(noToken.isEnabled());
        assertEquals("Falta TELEGRAM_BOT_TOKEN", noToken.disabledReason());
        assertEquals("Falta TELEGRAM_CHAT_ID", settings(TOKEN, " ").disabledReason());
        adapter(noToken).notify(alert("a"));
        assertEquals(1, metric("disabled"));
        assertThrows(IllegalStateException.class, () -> adapter.sendTest("admin"));
        assertTrue(api.calls().isEmpty());
        assertEquals(false, adapter.status().get("enabled"));
    }

    @Test void formatterEscapesHtmlAndTruncatesLongValues() {
        SecurityAlert alert = SecurityAlert.builder("T", SecurityAlert.Severity.WARNING, "<script>")
                .detail("Usuario", "a&b<c>\"d\"").detail("Largo", "x".repeat(500)).detail("Vacío", "")
                .occurredAt(Instant.parse("2026-01-01T00:00:00Z")).build();
        String text = TelegramMessageFormatter.format(alert, 0, ZoneId.of("UTC"));
        assertTrue(text.contains("&lt;script&gt;"));
        assertTrue(text.contains("a&amp;b&lt;c&gt;&quot;d&quot;"));
        assertFalse(text.contains("x".repeat(301)));
        assertFalse(text.contains("Vacío"), "los campos vacíos no se muestran");
        assertTrue(text.contains("ADVERTENCIA"));
    }

    @Test void proxyAlertExplainsTheRuleInPlainLanguage() {
        ProxyHistoryEvent event = new ProxyHistoryEvent();
        event.setId("e1"); event.setConnectionId(7L); event.setDatabaseName("ventas"); event.setDatabaseUser("app");
        event.setOrigin("10.0.0.5"); event.setDecision("blocked"); event.setRule("TAUTOLOGIA_OR");
        event.setTimestamp(Instant.parse("2026-11-12T15:00:00Z"));
        SecurityAlert alert = SecurityAlertFactory.proxyBlocked(event, "Ventas producción");
        assertEquals(SecurityAlert.Severity.CRITICAL, alert.severity());
        assertEquals("Ventas producción", alert.details().get("Conexión"));
        assertTrue(alert.details().get("Motivo").contains("OR 1=1"));
        assertEquals("PROXY_BLOCKED|7|app|TAUTOLOGIA_OR", alert.dedupKey());
        assertEquals(SecurityAlert.Severity.WARNING, SecurityAlertFactory.loginLocked("ana", "1.2.3.4", 600).severity());
        assertEquals("10 min aprox.", SecurityAlertFactory.loginLocked("ana", "1.2.3.4", 600).details().get("Desbloqueo en"));
    }

    @Test void commandsAnswerOnlyTheAuthorizedChat() throws Exception {
        TelegramSettings settings = settings(TOKEN, CHAT);
        adapter(settings);
        ProxyHistoryRepository proxy = mock(ProxyHistoryRepository.class);
        AuditLogRepository audit = mock(AuditLogRepository.class);
        when(proxy.countByDecisionAndTimestampAfter(eq("blocked"), any())).thenReturn(4L);
        when(proxy.countByDecisionAndTimestampAfter(eq("allowed"), any())).thenReturn(120L);
        when(audit.countByActionAndTimestampAfter(eq("LOGIN_FAILED"), any())).thenReturn(3L);
        TelegramCommandListener listener = new TelegramCommandListener(settings, client(settings), adapter, proxy, audit);

        listener.handle(json.readTree("{\"chat\":{\"id\":111},\"text\":\"/estado\"}"));
        assertTrue(api.messages().isEmpty(), "un chat ajeno no recibe datos");

        listener.handle(json.readTree("{\"chat\":{\"id\":" + CHAT + "},\"text\":\"/estado@DbShieldBot\"}"));
        String status = api.messages().get(0).body().path("text").asText();
        assertTrue(status.contains("Consultas bloqueadas: <b>4</b>"), status);
        assertTrue(status.contains("Consultas permitidas: <b>120</b>"), status);
        assertTrue(status.contains("Logins fallidos: <b>3</b>"), status);

        listener.handle(json.readTree("{\"chat\":{\"id\":" + CHAT + "},\"text\":\"/ayuda\"}"));
        assertTrue(api.messages().get(1).body().path("text").asText().contains("/estado"));
        listener.handle(json.readTree("{\"chat\":{\"id\":" + CHAT + "},\"text\":\"hola\"}"));
        assertEquals(2, api.messages().size(), "los textos que no son comandos se ignoran");
    }

    @Test void pollingSkipsOldMessagesAndProcessesNewCommands() throws Exception {
        TelegramSettings settings = settings(TOKEN, CHAT);
        adapter(settings);
        api.enqueue(200, "{\"ok\":true,\"result\":[{\"update_id\":40,\"message\":{\"chat\":{\"id\":" + CHAT + "},\"text\":\"/estado\"}}]}");
        api.enqueue(200, "{\"ok\":true,\"result\":[{\"update_id\":41,\"message\":{\"chat\":{\"id\":" + CHAT + "},\"text\":\"/ayuda\"}}]}");
        TelegramCommandListener listener = new TelegramCommandListener(settings, client(settings), adapter,
                mock(ProxyHistoryRepository.class), mock(AuditLogRepository.class));
        listener.start();
        try {
            api.awaitMessage(t -> t.contains("Bot de alertas"), Duration.ofSeconds(5));
        } finally { listener.stop(); }
        var updates = api.calls().stream().filter(c -> c.path().endsWith("/getUpdates")).toList();
        assertEquals(-1, updates.get(0).body().path("offset").asLong(), "primero se descarta el historial");
        assertEquals(41, updates.get(1).body().path("offset").asLong());
        assertTrue(api.messages().stream().noneMatch(m -> m.body().path("text").asText().contains("Estado")),
                "el /estado antiguo no se responde");
    }

    private void awaitMetric(String result, double expected) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline && metric(result) < expected) Thread.sleep(20);
        assertEquals(expected, metric(result));
    }

    static final class MutableClock extends Clock {
        private volatile Instant now;
        MutableClock(Instant now) { this.now = now; }
        void advance(Duration duration) { now = now.plus(duration); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
