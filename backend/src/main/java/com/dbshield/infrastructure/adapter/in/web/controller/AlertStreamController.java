package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.observability.AlertStreamService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

/** Alertas de bloqueo en tiempo real para la web (SSE). */
@RestController @RequestMapping("/api/v1/alerts") @RequiredArgsConstructor
public class AlertStreamController {
    private final AlertStreamService stream;

    /** Paso 1 (con JWT): ticket de un solo uso, válido 30 s. */
    @PostMapping("/stream-ticket")
    public Map<String, Object> ticket(Authentication authentication) {
        boolean admin = authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN_DBA") || a.getAuthority().equals("ADMIN_DBA"));
        return Map.of("ticket", stream.issueTicket(authentication.getName(), admin), "expiresInSeconds", 30);
    }

    /** Paso 2 (EventSource): abre el stream canjeando el ticket. */
    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter open(@RequestParam String ticket, HttpServletResponse response) {
        // Nginx no debe acumular el stream en su búfer: cada alerta sale al instante.
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Cache-Control", "no-store");
        return stream.open(ticket).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Ticket inválido, vencido o ya usado"));
    }
}
