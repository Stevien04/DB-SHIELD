package com.dbshield.domain.model;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Alerta de seguridad que DB-Shield notifica a canales externos (por ejemplo, Telegram).
 * Nunca debe contener contraseñas, tokens ni el texto completo de consultas SQL.
 *
 * @param type        tipo de evento (identificador estable, sin espacios)
 * @param severity    gravedad del evento
 * @param title       titulo corto legible
 * @param details     pares campo/valor en el orden en que se mostraran
 * @param occurredAt  momento del evento
 * @param dedupKey    clave para agrupar eventos repetidos y evitar spam
 * @param subjectUser cuenta de DB-Shield afectada por el evento (no quien lo provoca), o null si no se conoce
 * @param connectionId conexión (base de datos) afectada, o null si el evento no es de una base
 */
public record SecurityAlert(String type, Severity severity, String title,
                            Map<String, String> details, Instant occurredAt, String dedupKey,
                            String subjectUser, Long connectionId) {

    public enum Severity { INFO, WARNING, CRITICAL }

    public SecurityAlert {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(title, "title");
        occurredAt = occurredAt == null ? Instant.now() : occurredAt;
        details = details == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(details));
        dedupKey = dedupKey == null || dedupKey.isBlank() ? type : dedupKey;
        subjectUser = subjectUser == null || subjectUser.isBlank() ? null : subjectUser;
    }

    public SecurityAlert(String type, Severity severity, String title,
                         Map<String, String> details, Instant occurredAt, String dedupKey) {
        this(type, severity, title, details, occurredAt, dedupKey, null, null);
    }

    public static Builder builder(String type, Severity severity, String title) {
        return new Builder(type, severity, title);
    }

    public static final class Builder {
        private final String type;
        private final Severity severity;
        private final String title;
        private final Map<String, String> details = new LinkedHashMap<>();
        private Instant occurredAt;
        private String dedupKey;
        private String subjectUser;
        private Long connectionId;

        private Builder(String type, Severity severity, String title) {
            this.type = type; this.severity = severity; this.title = title;
        }

        public Builder detail(String name, String value) {
            if (value != null && !value.isBlank()) details.put(name, value);
            return this;
        }

        public Builder occurredAt(Instant value) { this.occurredAt = value; return this; }

        public Builder dedupKey(String value) { this.dedupKey = value; return this; }

        public Builder subjectUser(String value) { this.subjectUser = value; return this; }

        public Builder connectionId(Long value) { this.connectionId = value; return this; }

        public SecurityAlert build() {
            return new SecurityAlert(type, severity, title, details, occurredAt, dedupKey, subjectUser, connectionId);
        }
    }
}
