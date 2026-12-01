package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.application.port.out.ClientDatabasePort;
import com.dbshield.infrastructure.adapter.out.jdbc.PersistentClientDatabaseAdapter;
import com.dbshield.infrastructure.service.DatabaseAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;
import java.util.List;
import java.util.Map;

/**
 * Auditoría de cambios dentro de la base del cliente (extensión dbshield): quién cambió qué,
 * con los valores de antes y después. Solo el dueño de la conexión o un DBA.
 */
@RestController @RequestMapping("/api/v1/databases") @RequiredArgsConstructor
public class DatabaseAuditTrailController {
    private final DatabaseAccessService access;
    private final PersistentClientDatabaseAdapter adapter;
    private final ClientDatabasePort databases;

    @GetMapping("/{id}/audit-trail")
    public Map<String, Object> auditTrail(Principal user, @PathVariable long id, @RequestParam(defaultValue = "100") int limit) {
        if (limit < 1 || limit > 500) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Límite inválido");
        var db = adapter.map(access.require(user.getName(), id, false));
        try {
            List<Map<String, Object>> rows = databases.findAuditTrail(db, limit);
            return Map.of("content", rows,
                "scope", "Cambios registrados por el trigger de auditoría de la extensión dbshield en la base del cliente");
        } catch (IllegalStateException unavailable) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "No se pudo leer la auditoría de la base");
        }
    }
}
