package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.application.port.out.AuditPort;
import com.dbshield.infrastructure.adapter.out.telegram.TelegramClient;
import com.dbshield.infrastructure.notification.NotificationHistory;
import com.dbshield.infrastructure.notification.TelegramDirectory;
import com.dbshield.infrastructure.notification.TelegramLinkService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Notificaciones por Telegram: cada usuario gestiona solo su propia vinculación e historial.
 * La identidad sale siempre del token de sesión (Principal), nunca del cuerpo de la petición.
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/notifications")
@RequiredArgsConstructor
public class NotificationController {
    private final TelegramLinkService links;
    private final TelegramDirectory directory;
    private final NotificationHistory history;
    private final AuditPort audit;

    // ---------- Usuario autenticado ----------
    @GetMapping("/telegram/me")
    public Map<String, Object> myStatus(Principal user) {
        return links.status(user.getName());
    }

    @PostMapping("/telegram/me/link")
    public ResponseEntity<Map<String, Object>> createLink(Principal user) {
        try {
            TelegramLinkService.Code code = links.createCode(user.getName());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("deepLink", code.deepLink());
            body.put("code", code.code());
            body.put("botUsername", code.botUsername());
            body.put("expiresAt", code.expiresAt().toString());
            return ResponseEntity.ok(body);
        } catch (IllegalStateException unavailable) {
            return error(HttpStatus.CONFLICT, unavailable.getMessage());
        }
    }

    @DeleteMapping("/telegram/me")
    public Map<String, Object> unlink(Principal user) {
        boolean removed = links.unlink(user.getName());
        return Map.of("message", removed ? "Telegram desvinculado. Ya no recibirás alertas en ese chat." : "Tu cuenta no tenía Telegram vinculado.");
    }

    @PutMapping("/telegram/me/preferences")
    public ResponseEntity<Map<String, Object>> preferences(Principal user, @RequestBody(required = false) Map<String, Object> body) {
        if (body == null || !(body.get("personalAlerts") instanceof Boolean personal) || !(body.get("databaseAlerts") instanceof Boolean databases))
            return error(HttpStatus.BAD_REQUEST, "Preferencias inválidas.");
        try {
            links.updatePreferences(user.getName(), personal, databases);
            return ResponseEntity.ok(Map.of("message", "Preferencias guardadas."));
        } catch (IllegalStateException notLinked) {
            return error(HttpStatus.CONFLICT, notLinked.getMessage());
        }
    }

    @PostMapping("/telegram/me/test")
    public ResponseEntity<Map<String, Object>> test(Principal user) {
        try {
            links.sendTest(user.getName());
            return ResponseEntity.ok(Map.of("message", "Notificación de prueba enviada. Revisa tu Telegram."));
        } catch (IllegalStateException notLinked) {
            return error(HttpStatus.CONFLICT, notLinked.getMessage());
        } catch (TelegramClient.TelegramException failure) {
            String hint = failure.errorCode() == 403 ? "Bloqueaste al bot o borraste el chat. Vuelve a abrirlo y pulsa Iniciar." : failure.getMessage();
            return error(HttpStatus.BAD_GATEWAY, hint);
        }
    }

    @GetMapping("/telegram/me/history")
    public List<Map<String, Object>> myHistory(Principal user) {
        return history.list(user.getName(), 50);
    }

    // ---------- Administrador ----------
    @GetMapping("/admin/telegram/links")
    @PreAuthorize("hasRole('ADMIN_DBA')")
    public List<Map<String, Object>> linkedUsers() {
        return directory.linkedUsers();
    }

    @GetMapping("/admin/history")
    @PreAuthorize("hasRole('ADMIN_DBA')")
    public List<Map<String, Object>> fullHistory(@RequestParam(defaultValue = "100") int limit) {
        return history.list(null, limit);
    }

    @GetMapping("/admin/responsibles")
    @PreAuthorize("hasRole('ADMIN_DBA')")
    public List<Map<String, Object>> responsibles() {
        return directory.connectionsWithResponsibles();
    }

    @PostMapping("/admin/responsibles")
    @PreAuthorize("hasRole('ADMIN_DBA')")
    public ResponseEntity<Map<String, Object>> assign(Principal admin, @RequestBody(required = false) Map<String, Object> body) {
        if (body == null || !(body.get("connectionId") instanceof Number id) || !(body.get("username") instanceof String username) || username.isBlank() || username.length() > 100)
            return error(HttpStatus.BAD_REQUEST, "Indica la base y el usuario.");
        try {
            boolean added = directory.assign(id.longValue(), username.trim(), admin.getName());
            if (added) audit.logAdminAction(admin.getName(), "RESPONSABLE_ASIGNADO", "Conexión " + id.longValue() + " → " + username.trim());
            return ResponseEntity.ok(Map.of("message", added ? "Responsable asignado." : "Ese usuario ya es responsable (o propietario) de la base."));
        } catch (IllegalArgumentException invalid) {
            return error(HttpStatus.BAD_REQUEST, invalid.getMessage());
        }
    }

    @DeleteMapping("/admin/responsibles/{connectionId}/{username}")
    @PreAuthorize("hasRole('ADMIN_DBA')")
    public Map<String, Object> unassign(Principal admin, @PathVariable long connectionId, @PathVariable String username) {
        boolean removed = directory.unassign(connectionId, username);
        if (removed) audit.logAdminAction(admin.getName(), "RESPONSABLE_RETIRADO", "Conexión " + connectionId + " → " + username);
        return Map.of("message", removed ? "Responsable retirado." : "La asignación no existía.");
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message));
    }
}
