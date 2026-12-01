package com.dbshield.infrastructure.service;

import com.dbshield.application.port.out.SecurityAlertPort;
import com.dbshield.domain.model.SecurityAlert;
import com.dbshield.domain.model.SecurityAlert.Severity;
import com.dbshield.infrastructure.adapter.out.persistence.CustomerAgentRepository;
import com.dbshield.infrastructure.adapter.out.persistence.DatabaseConnectionRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.CustomerAgentEntity;
import com.dbshield.infrastructure.adapter.out.persistence.entity.DatabaseConnectionEntity;
import com.dbshield.infrastructure.adapter.out.persistence.entity.ProxyHistoryEvent;
import com.dbshield.infrastructure.observability.ProxyHistoryImporter;
import com.dbshield.infrastructure.observability.ProxyHistoryWriter;
import com.fasterxml.jackson.databind.JsonNode;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Agentes DB-Shield instalados en la nube del cliente (paso 10). El agente corre junto a la
 * base del cliente, con menos latencia y dentro de su red privada, y habla con el backend
 * solo hacia afuera: pide sus rutas, envía sus eventos y su latido.
 *
 * <p>Cada agente tiene su clave y solo puede reportar las conexiones que su dueño le
 * asignó; un agente comprometido no puede inventar alertas de bases ajenas.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CustomerAgentService {
    public static final int MAX_EVENTS_PER_BATCH = 500;
    static final Duration OFFLINE_AFTER = Duration.ofSeconds(120);
    private static final int FIRST_PORT = 15432, LAST_PORT = 15463;

    private final CustomerAgentRepository agents;
    private final DatabaseConnectionRepository connections;
    private final DatabaseAccessService access;
    private final ProxyHistoryWriter writer;
    private final ProxyHistoryImporter importer;
    private final SecurityAlertPort alerts;
    private final com.dbshield.infrastructure.adapter.out.persistence.UserRepository users;

    // --- Para el dueño (JWT) ---

    @Transactional
    public Map<String, Object> create(String owner, String name) {
        return create(owner, name, CustomerAgentEntity.KIND_AGENT);
    }

    @Transactional
    public Map<String, Object> create(String owner, String name, String kind) {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        String key = "dba_" + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        CustomerAgentEntity agent = new CustomerAgentEntity();
        agent.setOwner(owner);
        agent.setName(name);
        agent.setFingerprint(IntegrationKeyService.fingerprint(key));
        agent.setPrefix(key.substring(0, 12));
        agent.setKind(kind);
        agents.saveAndFlush(agent);
        return Map.of("id", agent.getId(), "key", key,
                "message", "Guarda esta clave en DBSHIELD_AGENT_KEY del agente. Solo se muestra una vez.");
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(String owner) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CustomerAgentEntity agent : agents.findByOwnerOrderByIdDesc(owner)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", agent.getId());
            row.put("name", agent.getName());
            row.put("prefix", agent.getPrefix());
            row.put("kind", agent.getKind());
            row.put("active", agent.isActive());
            row.put("online", online(agent));
            row.put("lastHeartbeat", agent.getLastHeartbeat());
            row.put("version", agent.getVersion());
            List<Map<String, Object>> assigned = new ArrayList<>();
            for (DatabaseConnectionEntity db : connections.findByAgentId(agent.getId())) {
                // Las bases protegidas dentro del motor no tienen puerto (null).
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", db.getId());
                item.put("name", db.getName());
                item.put("port", db.getAgentPort());
                assigned.add(item);
            }
            row.put("connections", assigned);
            out.add(row);
        }
        return out;
    }

    @Transactional
    public void revoke(String owner, long agentId) {
        CustomerAgentEntity agent = owned(owner, agentId);
        agent.setActive(false);
        // Sus bases vuelven a quedar sin agente del cliente.
        for (DatabaseConnectionEntity db : connections.findByAgentId(agentId)) {
            db.setAgentId(null);
            db.setAgentPort(null);
        }
    }

    /** Asigna una base a un agente y le reserva un puerto en ese agente. */
    @Transactional
    public Map<String, Object> assign(String owner, long agentId, long databaseId) {
        CustomerAgentEntity agent = owned(owner, agentId);
        if (!agent.isActive()) throw new ResponseStatusException(HttpStatus.CONFLICT, "El agente está revocado.");
        if (agent.inEngine()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Esa clave es de DB-Shield dentro del motor: protege una sola base.");
        DatabaseConnectionEntity db = access.require(owner, databaseId, true);
        if (!db.getOwner().equals(agent.getOwner())) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "La base y el agente deben ser del mismo dueño.");
        if (!ProxyRouteService.supported(db) || !db.isSslEnabled())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La base debe ser PostgreSQL o MySQL/MariaDB con SSL verificado.");
        if (!Objects.equals(db.getAgentId(), agentId)) {
            Set<Integer> used = new HashSet<>();
            connections.findByAgentId(agentId).forEach(other -> used.add(other.getAgentPort()));
            int port = FIRST_PORT;
            while (used.contains(port) && port <= LAST_PORT) port++;
            if (port > LAST_PORT) throw new ResponseStatusException(HttpStatus.CONFLICT, "El agente no tiene más puertos libres (máximo 32 bases).");
            db.setAgentId(agentId);
            db.setAgentPort(port);
            // La base deja de pasar por el agente del VPS.
            db.setProxyPort(null);
            connections.saveAndFlush(db);
        }
        return Map.of("databaseId", db.getId(), "agentId", agentId, "port", db.getAgentPort(),
                "message", "Apunta la aplicación al agente, puerto " + db.getAgentPort() + ".");
    }

    @Transactional
    public void unassign(String owner, long agentId, long databaseId) {
        owned(owner, agentId);
        DatabaseConnectionEntity db = access.require(owner, databaseId, false);
        if (!Objects.equals(db.getAgentId(), agentId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "La base no está asignada a ese agente.");
        db.setAgentId(null);
        db.setAgentPort(null);
    }

    private CustomerAgentEntity owned(String owner, long agentId) {
        CustomerAgentEntity agent = agents.findById(agentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Agente no encontrado."));
        if (!agent.getOwner().equals(owner) && !access.isAdmin(owner))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Agente no encontrado.");
        return agent;
    }

    // --- Para el agente (X-Agent-Key) ---

    @Transactional(readOnly = true)
    public CustomerAgentEntity authenticate(String key) {
        if (key == null || !key.matches("dba_[A-Za-z0-9_-]{43}"))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Clave de agente inválida.");
        CustomerAgentEntity agent = agents.findByFingerprintAndActiveTrue(IntegrationKeyService.fingerprint(key))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Clave de agente inválida o revocada."));
        // Si el dueño fue desactivado, sus agentes dejan de funcionar.
        if (users.findByUsername(agent.getOwner()).filter(u -> u.isActive()).isEmpty())
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Clave de agente inválida o revocada.");
        return agent;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> config(CustomerAgentEntity agent) {
        List<Map<String, Object>> routes = new ArrayList<>();
        List<Map<String, Object>> protectedDatabases = new ArrayList<>();
        for (DatabaseConnectionEntity db : connections.findByAgentId(agent.getId())) {
            if (!db.isActive()) continue;
            protectedDatabases.add(Map.of("id", db.getId(), "name", db.getName(),
                    "engine", "MYSQL".equals(db.getType()) ? "mysql" : "postgresql"));
            if (agent.inEngine() || !db.isSslEnabled() || !ProxyRouteService.supported(db) || db.getAgentPort() == null) continue;
            routes.add(ProxyRouteService.route(db, db.getAgentPort()));
        }
        return Map.of("agentId", agent.getId(), "kind", agent.getKind(), "connections", protectedDatabases, "routes", routes);
    }

    @Transactional
    public Map<String, Object> heartbeat(CustomerAgentEntity agent, JsonNode body) {
        CustomerAgentEntity fresh = agents.findById(agent.getId()).orElseThrow();
        boolean wasOffline = fresh.isOfflineAlerted();
        fresh.setLastHeartbeat(Instant.now());
        String version = body.path("version").asText("");
        fresh.setVersion(version.length() > 32 ? version.substring(0, 32) : version);
        String status = body.toString();
        fresh.setStatus(status.length() > 65536 ? status.substring(0, 65536) : status);
        fresh.setOfflineAlerted(false);
        if (wasOffline) log.info("Agente del cliente {} ({}) volvió a reportar", fresh.getId(), fresh.getName());
        return Map.of("ok", true);
    }

    /**
     * Guarda los eventos que el agente acumuló. Cada uno debe ser de una conexión asignada a
     * este agente; los demás se rechazan (el agente los descarta).
     */
    public Map<String, Object> ingest(CustomerAgentEntity agent, JsonNode body) {
        JsonNode events = body.path("events");
        if (!events.isArray()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Se espera {\"events\": [...]}.");
        if (events.size() > MAX_EVENTS_PER_BATCH) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Máximo " + MAX_EVENTS_PER_BATCH + " eventos por lote.");
        Set<Long> allowed = new HashSet<>();
        connections.findByAgentId(agent.getId()).forEach(db -> allowed.add(db.getId()));
        List<String> accepted = new ArrayList<>(), rejected = new ArrayList<>();
        for (JsonNode event : events) {
            String id = event.path("id").asText("");
            try {
                UUID.fromString(id);
            } catch (IllegalArgumentException invalid) {
                continue;
            }
            if (!event.path("connectionId").canConvertToLong() || !allowed.contains(event.path("connectionId").asLong())) {
                rejected.add(id);
                continue;
            }
            try {
                ProxyHistoryEvent saved = writer.persist(event);
                accepted.add(id);
                if (saved != null && saved.getRule() != null && !saved.getRule().isBlank()) importer.alertBlocked(saved);
            } catch (RuntimeException invalid) {
                log.warn("Evento inválido del agente del cliente {}: {}", agent.getId(), invalid.getMessage());
                rejected.add(id);
            }
        }
        return Map.of("accepted", accepted, "rejected", rejected);
    }

    // --- Vigilancia ---

    static boolean online(CustomerAgentEntity agent) {
        return agent.getLastHeartbeat() != null && agent.getLastHeartbeat().isAfter(Instant.now().minus(OFFLINE_AFTER));
    }

    /** Un agente que deja de reportar es un punto ciego: se avisa una vez por caída. */
    @Scheduled(fixedDelay = 60000)
    @Transactional
    public void checkOffline() {
        for (CustomerAgentEntity agent : agents.findByActiveTrueAndLastHeartbeatNotNull()) {
            if (online(agent) || agent.isOfflineAlerted()) continue;
            agent.setOfflineAlerted(true);
            try {
                alerts.notify(SecurityAlert.builder("AGENT_OFFLINE", Severity.CRITICAL, "Agente del cliente sin reportar")
                        .detail("Agente", agent.getName())
                        .detail("Último latido", String.valueOf(agent.getLastHeartbeat()))
                        .detail("Acción", "Revisa el contenedor del agente y su salida HTTPS hacia DB-Shield. "
                                + "Mientras no reporte, sus eventos se guardan en su disco")
                        .occurredAt(Instant.now())
                        .dedupKey("AGENT_OFFLINE|" + agent.getId())
                        .subjectUser(agent.getOwner())
                        .build());
            } catch (RuntimeException error) {
                log.warn("No se pudo avisar la caída del agente {}", agent.getId(), error);
            }
        }
    }
}
