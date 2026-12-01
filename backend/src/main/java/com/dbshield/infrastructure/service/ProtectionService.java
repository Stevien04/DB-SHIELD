package com.dbshield.infrastructure.service;

import com.dbshield.infrastructure.adapter.out.persistence.CustomerAgentRepository;
import com.dbshield.infrastructure.adapter.out.persistence.DatabaseConnectionRepository;
import com.dbshield.infrastructure.adapter.out.persistence.ProxyHistoryRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.CustomerAgentEntity;
import com.dbshield.infrastructure.adapter.out.persistence.entity.DatabaseConnectionEntity;
import com.dbshield.infrastructure.adapter.out.persistence.entity.ProxyHistoryEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Vista "Protección" del panel: por cada base del usuario, dónde corre DB-Shield y si está
 * funcionando.
 *
 * <ul>
 *   <li>ENGINE: dentro de su motor (extensión PostgreSQL o plugin MySQL), en su servidor;</li>
 *   <li>CUSTOMER_AGENT: agente en su nube, delante de la base (bases de un proveedor);</li>
 *   <li>DBSHIELD_SERVER: por el agente del servidor de DB-Shield (túnel SSH, opción heredada);</li>
 *   <li>NONE: sin protección.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class ProtectionService {
    private final DatabaseConnectionRepository connections;
    private final CustomerAgentRepository agents;
    private final ProxyHistoryRepository history;
    private final CustomerAgentService agentService;
    private final DatabaseAccessService access;
    private final ObjectMapper json;

    @Transactional(readOnly = true)
    public List<Map<String, Object>> overview(String owner) {
        Instant today = LocalDate.now(ZoneOffset.UTC).atStartOfDay().toInstant(ZoneOffset.UTC);
        List<Map<String, Object>> out = new ArrayList<>();
        for (DatabaseConnectionEntity db : connections.findByOwner(owner)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", db.getId());
            row.put("name", db.getName());
            row.put("host", db.getHost());
            row.put("port", db.getPort());
            row.put("engine", "MYSQL".equals(db.getType()) ? "mysql" : "postgresql");
            row.put("active", db.isActive());
            row.put("sslEnabled", db.isSslEnabled());
            CustomerAgentEntity agent = db.getAgentId() == null ? null : agents.findById(db.getAgentId()).filter(CustomerAgentEntity::isActive).orElse(null);
            String mode = agent != null ? (agent.inEngine() ? "ENGINE" : "CUSTOMER_AGENT") : db.getProxyPort() != null ? "DBSHIELD_SERVER" : "NONE";
            row.put("mode", mode);
            if (agent != null) {
                Map<String, Object> link = new LinkedHashMap<>();
                link.put("agentId", agent.getId());
                link.put("name", agent.getName());
                link.put("kind", agent.getKind());
                link.put("keyPrefix", agent.getPrefix());
                link.put("online", CustomerAgentService.online(agent));
                link.put("lastHeartbeat", agent.getLastHeartbeat());
                link.put("version", agent.getVersion());
                link.put("port", db.getAgentPort());
                link.put("details", details(agent.getStatus()));
                row.put("link", link);
            } else if (db.getProxyPort() != null) {
                row.put("link", Map.of("port", db.getProxyPort()));
            }
            row.put("blockedToday", history.countByConnectionIdAndDecisionAndTimestampAfter(db.getId(), "blocked", today));
            row.put("detectedToday", history.countDetected(db.getId(), today));
            ProxyHistoryEvent last = history.findFirstByConnectionIdAndRuleNotOrderByTimestampDesc(db.getId(), "");
            if (last != null) {
                row.put("lastAlert", Map.of("rule", last.getRule(), "timestamp", last.getTimestamp(),
                        "decision", last.getDecision(), "source", Objects.toString(last.getSource(), "")));
            }
            out.add(row);
        }
        return out;
    }

    /** Lo útil del último latido (versión del motor, modo, eventos pendientes), sin el resto. */
    private Map<String, Object> details(String status) {
        if (status == null) return Map.of();
        try {
            JsonNode node = json.readTree(status);
            Map<String, Object> out = new LinkedHashMap<>();
            for (String field : List.of("serverVersion", "mode", "enabled", "pendingEvents")) {
                if (node.has(field)) out.put(field, json.convertValue(node.get(field), Object.class));
            }
            return out;
        } catch (Exception ignored) {
            return Map.of();
        }
    }

    /**
     * "Instalar DB-Shield en mi motor": crea la clave de esta base (la anterior, si había, deja
     * de servir) y deja la base en modo ENGINE. La clave se muestra una sola vez.
     */
    @Transactional
    public Map<String, Object> enableEngine(String owner, long databaseId) {
        DatabaseConnectionEntity db = access.require(owner, databaseId, true);
        releaseCurrent(db);
        String kind = "MYSQL".equals(db.getType()) ? CustomerAgentEntity.KIND_MYSQL : CustomerAgentEntity.KIND_POSTGRES;
        Map<String, Object> created = agentService.create(db.getOwner(), "Motor: " + db.getName(), kind);
        db.setAgentId(((Number) created.get("id")).longValue());
        db.setAgentPort(null);
        db.setProxyPort(null);
        connections.saveAndFlush(db);
        Map<String, Object> result = new LinkedHashMap<>(created);
        result.put("kind", kind);
        result.put("databaseId", db.getId());
        return result;
    }

    /** Deja la base sin protección configurada (revoca la clave del motor, si la había). */
    @Transactional
    public void disable(String owner, long databaseId) {
        DatabaseConnectionEntity db = access.require(owner, databaseId, false);
        releaseCurrent(db);
        db.setAgentId(null);
        db.setAgentPort(null);
        db.setProxyPort(null);
        connections.saveAndFlush(db);
    }

    /** Una base tiene un solo modo: al cambiarlo, la clave de motor anterior se revoca. */
    private void releaseCurrent(DatabaseConnectionEntity db) {
        if (db.getAgentId() == null) return;
        agents.findById(db.getAgentId()).filter(CustomerAgentEntity::inEngine).ifPresent(old -> old.setActive(false));
        db.setAgentId(null);
        db.setAgentPort(null);
    }

    public static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Base no encontrada.");
    }
}
