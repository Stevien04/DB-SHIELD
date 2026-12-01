package com.dbshield.sdk;

import java.nio.charset.StandardCharsets;

/**
 * Revisa una consulta con el núcleo Rust, en el mismo proceso (sin red). Son las mismas
 * 10 reglas que aplican el agente y la extensión.
 */
public final class SqlInspector {
    private SqlInspector() {}

    /** {@code true} si la librería nativa está cargada en esta plataforma. */
    public static boolean available() {
        return NativeCore.LIB != null;
    }

    /** Motivo por el que no se pudo cargar la librería ({@code null} si se cargó). */
    public static Throwable loadError() {
        return NativeCore.LOAD_ERROR;
    }

    public static String coreVersion() {
        return available() ? NativeCore.LIB.dbshield_version() : null;
    }

    /**
     * Caché de decisiones del núcleo (en el proceso). Guarda solo "permitida" o la regla,
     * nunca el SQL. Tamaño: variable de entorno {@code DBSHIELD_DECISION_CACHE_SIZE}
     * (10000 por defecto; 0 la desactiva).
     */
    public record CacheStats(long hits, long misses, long entries) {}

    /** {@code null} si la librería nativa no está disponible. */
    public static CacheStats cacheStats() {
        if (!available()) {
            return null;
        }
        long[] out = new long[3];
        NativeCore.LIB.dbshield_cache_stats(out);
        return new CacheStats(out[0], out[1], out[2]);
    }

    /**
     * @throws IllegalStateException si la librería nativa no está disponible.
     */
    public static Decision inspect(String sql, Engine engine) {
        if (!available()) {
            throw new IllegalStateException("La librería nativa de DB-Shield no está disponible", NativeCore.LOAD_ERROR);
        }
        if (sql == null || engine == null) {
            throw new IllegalArgumentException("sql y engine son obligatorios");
        }
        byte[] bytes = sql.getBytes(StandardCharsets.UTF_8);
        int result = NativeCore.LIB.dbshield_inspect(bytes, bytes.length, engine.nativeId);
        if (result == 0) {
            return Decision.ALLOWED;
        }
        if (result > 0 && result < NativeCore.RULES.length) {
            return new Decision(NativeCore.RULES[result]);
        }
        throw new IllegalStateException("Respuesta inesperada del núcleo: " + result);
    }
}
