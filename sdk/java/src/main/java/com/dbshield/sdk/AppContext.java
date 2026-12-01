package com.dbshield.sdk;

/**
 * Quién hace la consulta según la aplicación: usuario final, IP real del visitante y
 * ruta (página o endpoint). Cualquier campo puede ser {@code null}.
 */
public record AppContext(String user, String ip, String route) {
    public boolean isEmpty() {
        return user == null && ip == null && route == null;
    }
}
