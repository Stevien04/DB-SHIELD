package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.application.port.in.ThreatManageUseCase;
import com.dbshield.domain.model.Threat;
import com.dbshield.infrastructure.service.JiraIntegrationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/v1/threats")
@RequiredArgsConstructor
public class ThreatController {

    private final ThreatManageUseCase threatManageUseCase;
    private final JiraIntegrationService jira;
    private final com.dbshield.infrastructure.notification.TelegramNotificationDispatcher notifications;

    // RA-08: Lista filtrada por BDs del usuario
    @GetMapping
    public ResponseEntity<List<Threat>> listThreats(Principal principal) {
        List<Threat> threats = threatManageUseCase.listThreats(principal.getName());
        jira.syncThreatsAsync(principal.getName(), threats); // Ticket en Jira por cada registro nuevo en cuarentena (asíncrono)
        notifications.notifyQuarantined(threats); // Aviso por Telegram a los responsables de la base (una vez por registro)
        return ResponseEntity.ok(threats);
    }

    // RA-06: Restaurar (Solo DBA)
    
    @PostMapping("/{clientDbId}/{pkValue}/restore")
    public ResponseEntity<Void> restoreThreat(
            Principal principal,
            @PathVariable Long clientDbId,
            @PathVariable String pkValue) {
        threatManageUseCase.restoreThreat(principal.getName(), clientDbId, pkValue);
        jira.resolveThreatAsync(clientDbId, pkValue, "RESTAURADO", principal.getName());
        return ResponseEntity.ok().build();
    }

    // RA-09: Depurar (Solo DBA)
    
    @DeleteMapping("/{clientDbId}/{pkValue}")
    public ResponseEntity<Void> purgeThreat(
            Principal principal,
            @PathVariable Long clientDbId,
            @PathVariable String pkValue) {
        threatManageUseCase.purgeThreat(principal.getName(), clientDbId, pkValue);
        jira.resolveThreatAsync(clientDbId, pkValue, "DEPURADO", principal.getName());
        return ResponseEntity.noContent().build();
    }
}
