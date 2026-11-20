package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.application.port.out.AuditPort;
import com.dbshield.infrastructure.adapter.out.telegram.TelegramAlertAdapter;
import com.dbshield.infrastructure.adapter.out.telegram.TelegramClient;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.Map;

/** Estado de la integración con Telegram y envío de un mensaje de prueba (solo ADMIN_DBA). */
@RestController
@RequestMapping("/api/v1/admin/integrations/telegram")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN_DBA')")
public class TelegramIntegrationController {
    private final TelegramAlertAdapter telegram;
    private final AuditPort auditPort;

    @GetMapping
    public Map<String, Object> status() {
        return telegram.status();
    }

    @PostMapping("/test")
    public ResponseEntity<Map<String, Object>> sendTest(Principal user) {
        auditPort.logAdminAction(user.getName(), "TELEGRAM_TEST_PRE", "Solicitud de mensaje de prueba a Telegram");
        try {
            telegram.sendTest(user.getName());
            return ResponseEntity.ok(Map.of("sent", true, "message", "Mensaje de prueba enviado a Telegram."));
        } catch (IllegalStateException notConfigured) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("sent", false, "message", notConfigured.getMessage()));
        } catch (TelegramClient.TelegramException error) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("sent", false, "message", error.getMessage()));
        }
    }
}
