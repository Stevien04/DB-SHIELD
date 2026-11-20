package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.security.JwtService;
import com.dbshield.infrastructure.security.SessionRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;

/** Solo usuarios autenticados: las sesiones de otros usuarios nunca se exponen. */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class SessionController {
    private final SessionRegistry sessions;
    private final JwtService jwt;
    private final com.dbshield.application.port.out.AuditPort audit;

    @GetMapping("/sessions")
    public List<SessionRegistry.SessionView> list(Authentication authentication) {
        return sessions.list(authentication.getName());
    }
    /** Historial de accesos de la propia cuenta (últimos 50), tomado de la bitácora encadenada. */
    private static final List<String> ACCESS_ACTIONS = List.of("LOGIN", "GOOGLE_LOGIN", "LOGIN_FAILED",
            "LOGOUT_PRE", "LOGOUT_ALL_PRE", "SESSION_REVOKE_PRE");
    private final com.dbshield.infrastructure.adapter.out.persistence.AuditLogRepository auditLogs;

    @GetMapping("/sessions/history")
    public List<Map<String, Object>> history(Authentication authentication) {
        return auditLogs.findTop50ByUsernameAndActionInOrderByIdDesc(authentication.getName(), ACCESS_ACTIONS)
                .stream().map(e -> Map.<String, Object>of(
                        "id", e.getId(),
                        "timestamp", String.valueOf(e.getTimestamp()),
                        "action", e.getAction(),
                        "details", e.getDetails() == null ? "" : e.getDetails()))
                .toList();
    }
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(Authentication authentication,
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization) {
        String id = jwt.sessionId(authorization.substring(7));
        audit.logAdminAction(authentication.getName(), "LOGOUT_PRE", "Solicitud de cierre de la sesión actual");
        sessions.revoke(authentication.getName(), id);
        return ResponseEntity.noContent().build();
    }
    @PostMapping("/logout-all")
    public ResponseEntity<Void> logoutAll(Authentication authentication) {
        audit.logAdminAction(authentication.getName(), "LOGOUT_ALL_PRE", "Solicitud de cierre de todas las sesiones");
        sessions.revokeAll(authentication.getName());
        return ResponseEntity.noContent().build();
    }
    @DeleteMapping("/sessions/{sessionId}")
    public ResponseEntity<Void> revoke(Authentication authentication, @PathVariable String sessionId) {
        audit.logAdminAction(authentication.getName(), "SESSION_REVOKE_PRE", "Solicitud de revocación individual");
        sessions.revoke(authentication.getName(), sessionId);
        return ResponseEntity.noContent().build();
    }
}
