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
        // Campos del agente Rust (opcionales): motor y contexto declarado por la aplicación.
        event.setEngine(optional(value,"engine",32));
        event.setAppUser(optional(value,"appUser",256));
        event.setClientIp(optional(value,"clientIp",64));
        event.setAppRoute(optional(value,"appRoute",256));
        // Monitoreo de salida (extensión dbshield).
        event.setOperation(optional(value,"operation",16));
        if(value.path("tables").isArray()) {
            var names=new java.util.ArrayList<String>();
            value.path("tables").forEach(t -> names.add(t.asText()));
            String joined=String.join(",",names);
            event.setTableNames(joined.isEmpty()?null:joined.length()>512?joined.substring(0,512):joined);
        }
        if(value.path("rows").canConvertToLong()) event.setRowCount(value.path("rows").asLong());
        if(value.path("durationMs").isNumber()) event.setDurationMs(value.path("durationMs").asDouble());
        event.setSource(optional(value,"source",32));
        return events.saveAndFlush(event);
    }
    private static String optional(JsonNode value,String field,int max) {
        if(!value.hasNonNull(field)) return null;
        String text=value.path(field).asText("").strip();
        if(text.isEmpty()) return null;
        return text.length()>max?text.substring(0,max):text;
    }
}
