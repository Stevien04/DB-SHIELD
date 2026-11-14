package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.service.JiraIntegrationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.Map;

/** Configuración de la integración con Jira del usuario autenticado. El token nunca se devuelve. */
@RestController @RequestMapping("/api/v1/jira") @RequiredArgsConstructor
public class JiraController {
    private final JiraIntegrationService jira;
    public record ConfigRequest(@NotBlank @Size(max = 200) String site, @NotBlank @Size(max = 200) String email, @Size(max = 400) String token,
                                @NotBlank @Size(max = 20) String project, boolean attacks, boolean quarantine, boolean failures,
                                @Size(max = 200) String assignee, boolean active) {}

    @GetMapping("/config") public Map<String, Object> status(Principal user) { return jira.status(user.getName()); }
    @PutMapping("/config") public Map<String, Object> save(Principal user, @Valid @RequestBody ConfigRequest r) {
        return jira.save(user.getName(), r.site(), r.email(), r.token(), r.project(), r.attacks(), r.quarantine(), r.failures(), r.assignee(), r.active());
    }
    @DeleteMapping("/config") public Map<String, Object> delete(Principal user) { jira.delete(user.getName()); return Map.of("message", "Jira desconectado."); }
    @PostMapping("/test") public Map<String, Object> test(Principal user) { return jira.sendTest(user.getName()); }
}
