package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.service.CustomerAgentService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** Agentes en la nube del cliente: gestión (dueño, JWT) y enlace del agente (X-Agent-Key). */
@RestController
@RequestMapping("/api/v1/agents")
@RequiredArgsConstructor
public class CustomerAgentController {
    private final CustomerAgentService service;

    public record CreateRequest(@NotBlank @Size(max = 100) String name) {}

    @PostMapping
    public Map<String, Object> create(Principal user, @Valid @RequestBody CreateRequest req) {
        return service.create(user.getName(), req.name().trim());
    }

    @GetMapping
    public List<Map<String, Object>> list(Principal user) {
        return service.list(user.getName());
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> revoke(Principal user, @PathVariable long id) {
        service.revoke(user.getName(), id);
        return Map.of("message", "Agente revocado. Sus bases quedaron sin agente del cliente.");
    }

    @PutMapping("/{id}/connections/{databaseId}")
    public Map<String, Object> assign(Principal user, @PathVariable long id, @PathVariable long databaseId) {
        return service.assign(user.getName(), id, databaseId);
    }

    @DeleteMapping("/{id}/connections/{databaseId}")
    public Map<String, Object> unassign(Principal user, @PathVariable long id, @PathVariable long databaseId) {
        service.unassign(user.getName(), id, databaseId);
        return Map.of("message", "La base ya no pasa por ese agente.");
    }

    // --- Enlace del agente: solo salida desde la red del cliente ---

    @GetMapping("/uplink/config")
    public Map<String, Object> config(@RequestHeader(value = "X-Agent-Key", required = false) String key) {
        return service.config(service.authenticate(key));
    }

    @PostMapping("/uplink/heartbeat")
    public Map<String, Object> heartbeat(@RequestHeader(value = "X-Agent-Key", required = false) String key, @RequestBody JsonNode body) {
        return service.heartbeat(service.authenticate(key), body);
    }

    @PostMapping("/uplink/events")
    public Map<String, Object> events(@RequestHeader(value = "X-Agent-Key", required = false) String key, @RequestBody JsonNode body) {
        return service.ingest(service.authenticate(key), body);
    }
}
