package com.dbshield.infrastructure.adapter.out.telegram;

import com.dbshield.infrastructure.adapter.in.web.controller.NotificationController;
import com.dbshield.infrastructure.adapter.out.persistence.AuditLogRepository;
import com.dbshield.infrastructure.adapter.out.persistence.ProxyHistoryRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** El bot procesa "/start <código>" de cualquier chat privado sin exponer datos administrativos. */
class TelegramLinkCommandTest {
    final ObjectMapper json = new ObjectMapper();
    final TelegramSettings settings = new TelegramSettings(true, "TOKEN", "999", "http://127.0.0.1:1", 60, true, "UTC");
    final TelegramAlertAdapter alerts = mock(TelegramAlertAdapter.class);

    TelegramCommandListener listener(TelegramCommandListener.LinkHandler handler) {
        return new TelegramCommandListener(settings, mock(TelegramClient.class), alerts,
                mock(ProxyHistoryRepository.class), mock(AuditLogRepository.class), handler);
    }

    @Test void startWithCodeIsValidatedByTheBackend() throws Exception {
        AtomicReference<String> received = new AtomicReference<>();
        var listener = listener((code, chat, user, type) -> { received.set(code + "|" + chat + "|" + user + "|" + type); return "ok"; });
        listener.handle(json.readTree("{\"chat\":{\"id\":555,\"type\":\"private\"},\"from\":{\"username\":\"ana_tg\"},\"text\":\"/start CODIGO_SEGURO\"}"));
        assertEquals("CODIGO_SEGURO|555|ana_tg|private", received.get());
        verify(alerts).replyTo("555", "ok");
    }

    @Test void foreignChatsGetNoAdminData() throws Exception {
        var listener = listener((code, chat, user, type) -> "ok");
        listener.handle(json.readTree("{\"chat\":{\"id\":555,\"type\":\"private\"},\"text\":\"/estado\"}"));
        verify(alerts, never()).reply(any());
        verify(alerts, never()).replyTo(any(), any());
        listener.handle(json.readTree("{\"chat\":{\"id\":555,\"type\":\"private\"},\"text\":\"/start\"}"));
        verify(alerts).replyTo(eq("555"), contains("Conectar mi Telegram"));
    }

    @Test void linkingFailuresDoNotBreakThePoller() throws Exception {
        var listener = listener((code, chat, user, type) -> { throw new IllegalStateException("db caída"); });
        assertDoesNotThrow(() -> listener.handle(json.readTree("{\"chat\":{\"id\":555,\"type\":\"private\"},\"text\":\"/start ABC\"}")));
        verify(alerts).replyTo(eq("555"), contains("No se pudo completar"));
    }

    @Test void adminEndpointsRequireAdminRole() {
        for (Method m : NotificationController.class.getDeclaredMethods()) {
            boolean admin = Arrays.stream(m.getAnnotations()).anyMatch(a -> a.toString().contains("/admin/"));
            if (!admin) continue;
            PreAuthorize rule = m.getAnnotation(PreAuthorize.class);
            assertNotNull(rule, m.getName() + " debe exigir rol");
            assertEquals("hasRole('ADMIN_DBA')", rule.value());
        }
    }
}
