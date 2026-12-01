package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.service.ProtectionService;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** Página "Protección" del panel: dónde corre DB-Shield para cada base y su estado. */
@RestController
@RequestMapping("/api/v1/protection")
@RequiredArgsConstructor
public class ProtectionController {
    private final ProtectionService service;

    @GetMapping
    public List<Map<String, Object>> overview(Principal user) {
        return service.overview(user.getName());
    }

    /** Instalar DB-Shield dentro del motor de esta base: devuelve la clave (una sola vez). */
    @PostMapping("/{databaseId}/engine")
    public Map<String, Object> enableEngine(Principal user, @PathVariable long databaseId) {
        return service.enableEngine(user.getName(), databaseId);
    }

    @DeleteMapping("/{databaseId}")
    public Map<String, Object> disable(Principal user, @PathVariable long databaseId) {
        service.disable(user.getName(), databaseId);
        return Map.of("message", "La base quedó sin protección configurada.");
    }
}
