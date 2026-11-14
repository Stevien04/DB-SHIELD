package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.adapter.out.persistence.AuditLogRepository;
import com.dbshield.infrastructure.adapter.out.persistence.DatabaseConnectionRepository;
import com.dbshield.infrastructure.adapter.out.persistence.ProxyHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

/**
 * Resumen de seguridad para los paneles de administración: cifras reales del
 * historial del proxy y de la bitácora. No contiene consultas SQL ni contraseñas.
 */
@RestController
@RequestMapping("/api/v1/admin/security-summary")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN_DBA')")
public class SecuritySummaryController {
    private final ProxyHistoryRepository history;
    private final DatabaseConnectionRepository connections;
    private final AuditLogRepository audits;

    @GetMapping
    public Map<String, Object> summary() {
        Instant since = Instant.now().minus(Duration.ofHours(24));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("allowed", history.countByDecision("allowed"));
        result.put("blocked", history.countByDecision("blocked"));
        result.put("allowed24h", history.countByDecisionAndTimestampAfter("allowed", since));
        result.put("blocked24h", history.countByDecisionAndTimestampAfter("blocked", since));
        result.put("failedLogins24h", audits.countByActionAndTimestampAfter("LOGIN_FAILED", LocalDateTime.ofInstant(since, ZoneOffset.UTC)));

        Map<String, Long> byRule = new TreeMap<>();
        for (var row : history.countBlockedByRule())
            byRule.merge(row.getRuleName() == null || row.getRuleName().isBlank() ? "SIN_REGLA" : row.getRuleName(), row.getTotal(), Long::sum);
        result.put("blockedByRule", byRule);

        Map<Long, long[]> perConnection = new HashMap<>();
        for (var row : history.countByConnectionAndDecision())
            if (row.getConnectionId() != null)
                perConnection.computeIfAbsent(row.getConnectionId(), id -> new long[2])["blocked".equals(row.getDecision()) ? 1 : 0] += row.getTotal();
        // Ruta predeterminada: se asocia por base y usuario, igual que el historial de cada conexión.
        Map<String, long[]> defaultRoute = new HashMap<>();
        for (var row : history.countDefaultRouteByDatabase())
            defaultRoute.computeIfAbsent(row.getDatabaseName() + "|" + row.getDatabaseUser(), k -> new long[2])["blocked".equals(row.getDecision()) ? 1 : 0] += row.getTotal();
        Set<String> matched = new HashSet<>();
        List<Map<String, Object>> list = new ArrayList<>();
        for (var c : connections.findAll(org.springframework.data.domain.Sort.by("id"))) {
            long[] counts = c.getProxyPort() != null ? perConnection.getOrDefault(c.getId(), new long[2])
                    : defaultRoute.getOrDefault(c.getName() + "|" + c.getUsername(), new long[2]);
            if (c.getProxyPort() == null) matched.add(c.getName() + "|" + c.getUsername());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", c.getId());
            item.put("name", c.getName());
            item.put("owner", c.getOwner());
            item.put("type", c.getType());
            item.put("host", c.getHost());
            item.put("active", c.isActive());
            item.put("proxyEnabled", c.getProxyPort() != null);
            item.put("allowed", counts[0]);
            item.put("blocked", counts[1]);
            list.add(item);
        }
        result.put("connections", list);
        long[] unassigned = new long[2];
        defaultRoute.forEach((key, v) -> { if (!matched.contains(key)) { unassigned[0] += v[0]; unassigned[1] += v[1]; } });
        result.put("unassigned", Map.of("allowed", unassigned[0], "blocked", unassigned[1]));
        result.put("generatedAt", Instant.now().toString());
        return result;
    }
}
