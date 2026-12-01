package com.dbshield.sdk;

/** Resultado del núcleo: {@code rule} es {@code null} si la consulta está permitida. */
public record Decision(String rule) {
    public static final Decision ALLOWED = new Decision(null);

    public boolean allowed() {
        return rule == null;
    }
}
