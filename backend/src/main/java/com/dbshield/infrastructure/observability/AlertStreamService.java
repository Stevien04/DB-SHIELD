package com.dbshield.infrastructure.observability;

import com.dbshield.infrastructure.adapter.out.persistence.DatabaseConnectionRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.DatabaseConnectionEntity;
import com.dbshield.infrastructure.adapter.out.persistence.entity.ProxyHistoryEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Alertas en tiempo real hacia la web (Server-Sent Events).
 *
 * <p>El navegador no puede enviar el JWT en un {@code EventSource}, así que primero pide un
 * ticket de un solo uso (30 s) con su sesión normal y abre el stream con ese ticket. El JWT
 * nunca viaja en la URL.</p>
 *
 * <p>Visibilidad: un ADMIN_DBA recibe todos los bloqueos; cualquier otro usuario solo los de
 * las conexiones de las que es dueño (mismo criterio que el historial por base).</p>
 */
@Slf4j @Service @RequiredArgsConstructor
public class AlertStreamService {
    static final Duration TICKET_TTL = Duration.ofSeconds(30);
    static final long STREAM_TIMEOUT_MS = Duration.ofMinutes(30).toMillis();
    static final int MAX_STREAMS_PER_USER = 5;
    static final int MAX_STREAMS = 500;

    private final DatabaseConnectionRepository connections;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final List<Subscriber> subscribers = new CopyOnWriteArrayList<>();

    record Ticket(String username, boolean admin, Instant expires) {}
    record Subscriber(String username, boolean admin, SseEmitter emitter) {}

    /** Datos que recibe la web. Nunca incluye SQL. */
    public record BlockedAlert(String id, Instant timestamp, String rule, String ruleDescription,
                               String database, String databaseUser, String origin, Long connectionId,
                               String connectionName, String engine, String appUser, String clientIp,
                               String appRoute, String decision, String operation, String tables, Long rows, String source) {}

    public String issueTicket(String username, boolean admin) {
        purgeExpiredTickets();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        tickets.put(ticket, new Ticket(username, admin, Instant.now().plus(TICKET_TTL)));
        return ticket;
    }

    /** Canjea el ticket (una sola vez) y abre el stream; vacío si el ticket no es válido. */
    public Optional<SseEmitter> open(String ticket) {
        Ticket found = ticket == null ? null : tickets.remove(ticket);
        if (found == null || found.expires().isBefore(Instant.now())) return Optional.empty();
        long mine = subscribers.stream().filter(s -> s.username().equals(found.username())).count();
        if (mine >= MAX_STREAMS_PER_USER || subscribers.size() >= MAX_STREAMS) return Optional.empty();

        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        Subscriber subscriber = new Subscriber(found.username(), found.admin(), emitter);
        subscribers.add(subscriber);
        Runnable remove = () -> subscribers.remove(subscriber);
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(error -> remove.run());
        try {
            emitter.send(SseEmitter.event().name("ready").data(Map.of("connected", true), MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException error) {
            remove.run();
            return Optional.empty();
        }
        return Optional.of(emitter);
    }

    /** Envía el bloqueo a quienes pueden verlo. Nunca lanza: una web caída no frena las demás alertas. */
    public void publishBlocked(ProxyHistoryEvent event, String connectionName) {
        if (subscribers.isEmpty()) return;
        try {
            Set<String> owners = ownersOf(event);
            String rule = event.getRule() == null ? "" : event.getRule();
            BlockedAlert alert = new BlockedAlert(event.getId(), event.getTimestamp(), rule,
                    SecurityAlertFactory.PROXY_RULES.getOrDefault(rule, "Consulta rechazada por la política de seguridad"),
                    event.getDatabaseName(), event.getDatabaseUser(), event.getOrigin(), event.getConnectionId(),
                    connectionName, event.getEngine(), event.getAppUser(), event.getClientIp(), event.getAppRoute(),
                    event.getDecision(), event.getOperation(), event.getTableNames(), event.getRowCount(), event.getSource());
            for (Subscriber subscriber : subscribers) {
                if (subscriber.admin() || owners.contains(subscriber.username())) send(subscriber, alert);
            }
        } catch (RuntimeException error) {
            log.warn("No se pudo publicar el bloqueo {} en tiempo real", event.getId(), error);
        }
    }

    /** Comentario SSE cada 25 s: mantiene viva la conexión a través de Nginx y proxies. */
    @Scheduled(fixedRate = 25000)
    public void keepAlive() {
        for (Subscriber subscriber : subscribers) {
            try {
                subscriber.emitter().send(SseEmitter.event().comment("ping"));
            } catch (IOException | IllegalStateException error) {
                subscribers.remove(subscriber);
            }
        }
        purgeExpiredTickets();
    }

    int activeStreams() { return subscribers.size(); }

    private void send(Subscriber subscriber, BlockedAlert alert) {
        try {
            subscriber.emitter().send(SseEmitter.event().id(alert.id()).name("blocked").data(alert, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException error) {
            subscribers.remove(subscriber);
        }
    }

    /** Dueños de la base del evento: por conexión externa (connectionId) o, en la base interna, por nombre y usuario. */
    private Set<String> ownersOf(ProxyHistoryEvent event) {
        if (event.getConnectionId() != null) {
            return connections.findById(event.getConnectionId())
                    .map(c -> Set.of(c.getOwner())).orElse(Set.of());
        }
        Set<String> owners = new HashSet<>();
        for (DatabaseConnectionEntity c : connections.findAll()) {
            if (c.getProxyPort() == null && Objects.equals(c.getName(), event.getDatabaseName())
                    && Objects.equals(c.getUsername(), event.getDatabaseUser())) owners.add(c.getOwner());
        }
        return owners;
    }

    private void purgeExpiredTickets() {
        Instant now = Instant.now();
        tickets.values().removeIf(t -> t.expires().isBefore(now));
    }
}
