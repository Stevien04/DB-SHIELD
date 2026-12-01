package com.dbshield.sdk;

import java.sql.SQLException;

/**
 * La consulta incumple una regla y el SDK no la envió. Usa el mismo SQLSTATE que el
 * agente y la extensión de PostgreSQL (42501), así que la aplicación la maneja igual
 * venga de donde venga el bloqueo.
 */
public class SqlBlockedException extends SQLException {
    private final String rule;

    public SqlBlockedException(String rule) {
        super("DB-Shield bloqueó la consulta. Regla: " + rule, "42501", 1227);
        this.rule = rule;
    }

    public String getRule() {
        return rule;
    }
}
