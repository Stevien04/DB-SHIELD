package com.dbshield.infrastructure.observability;
import com.dbshield.infrastructure.adapter.out.persistence.ProxyHistoryRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.ProxyHistoryEvent;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.UUID;
@Service @RequiredArgsConstructor
public class ProxyHistoryWriter {
    private final ProxyHistoryRepository events;
    /** Guarda el evento y lo devuelve; devuelve null si ya existía (reintento idempotente). */
    @Transactional public ProxyHistoryEvent persist(JsonNode value) {
        String id=UUID.fromString(value.path("id").asText()).toString();
        if(events.existsById(id)) return null;
        ProxyHistoryEvent event=new ProxyHistoryEvent();
        event.setId(id); event.setTimestamp(Instant.parse(value.path("timestamp").asText()));
        event.setConnectionId(value.has("connectionId")?value.path("connectionId").asLong():null);
        event.setDatabaseName(value.path("database").asText());
        event.setDatabaseUser(value.path("username").asText());
        event.setOrigin(value.path("origin").asText());
        String decision=value.path("decision").asText();
        if(!decision.equals("allowed") && !decision.equals("blocked")) throw new IllegalArgumentException("Decision inválida");
        event.setDecision(decision); event.setRule(value.path("rule").asText(""));
        return events.saveAndFlush(event);
    }
}
