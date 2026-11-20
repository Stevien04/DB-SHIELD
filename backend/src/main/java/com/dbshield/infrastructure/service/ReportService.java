package com.dbshield.infrastructure.service;

import com.dbshield.application.port.in.ThreatManageUseCase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Datos de análisis para Power BI. Cada método devuelve filas planas (una tabla por endpoint)
 * y solo incluye conexiones del usuario dueño de la clave (o todas si es ADMIN_DBA).
 * Nunca expone SQL, parámetros, contraseñas ni certificados.
 */
@Service @RequiredArgsConstructor @Slf4j
public class ReportService {
    static final int MAX_ROWS = 50_000;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final DatabaseAccessService access;
    private final ThreatManageUseCase threats;
    @Value("${DBSHIELD_PROXY_EVENTS_DIR:}") private String eventsDir;
    @Value("${DBSHIELD_PUBLIC_HOST:}") private String publicHost;
    @Value("${DBSHIELD_INTERNAL_HOST:}") private String internalHost;

    /** Caché de eventos del proxy: se vuelve a leer solo si los archivos cambian (tamaño/fecha). */
    private record EventCache(String signature, List<JsonNode> events) {}
    private volatile EventCache cache = new EventCache("", List.of());

    record Connection(long id, String owner, String name, String engine, boolean active, String host, int port, Integer proxyPort) {
        boolean protectedByProxy(Set<String> internalHosts) {
            return proxyPort != null || ("POSTGRES".equals(engine) && port == 5432 && internalHosts.contains(host));
        }
    }

    List<Connection> connections(String owner) {
        String sql = "SELECT id,propietario,nombre,motor,activa,host,puerto,puerto_proxy FROM sistema.conexiones_bases_datos";
        var mapperRow = (org.springframework.jdbc.core.RowMapper<Connection>) (rs, n) -> new Connection(rs.getLong(1), rs.getString(2), rs.getString(3),
            rs.getString(4), rs.getBoolean(5), rs.getString(6), rs.getInt(7), (Integer) rs.getObject(8)) ;
        return access.isAdmin(owner) ? jdbc.query(sql + " ORDER BY id", mapperRow) : jdbc.query(sql + " WHERE propietario=? ORDER BY id", mapperRow, owner);
    }

    private Set<String> internalHosts() {
        Set<String> hosts = new HashSet<>(List.of("127.0.0.1", "localhost"));
        if (publicHost != null && !publicHost.isBlank()) hosts.add(publicHost);
        if (internalHost != null && !internalHost.isBlank()) hosts.add(internalHost);
        return hosts;
    }

    public List<Map<String, Object>> conexiones(String owner) {
        Set<String> internal = internalHosts();
        return connections(owner).stream().map(c -> row(
            "conexion_id", c.id(), "conexion", c.name(), "motor", c.engine(), "propietario", c.owner(),
            "activa", c.active(), "protegida_por_proxy", c.protectedByProxy(internal))).toList();
    }

    public List<Map<String, Object>> bloqueos(String owner) {
        List<Connection> mine = connections(owner);
        Set<String> internal = internalHosts();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode event : readEvents()) {
            Connection match = matchConnection(event, mine, internal);
            if (match == null) continue;
            OffsetDateTime at;
            try { at = OffsetDateTime.parse(event.path("timestamp").asText()); } catch (Exception ignored) { continue; }
            rows.add(row("evento_id", event.path("id").asText(), "fecha_hora", at.toString(), "fecha", at.toLocalDate().toString(),
                "hora", at.getHour(), "dia_semana", at.getDayOfWeek().getValue(), "conexion_id", match.id(), "conexion", match.name(),
                "regla", event.path("rule").asText(), "categoria", category(event.path("rule").asText()),
                "usuario_bd", event.path("username").asText(), "origen", event.path("origin").asText()));
        }
        rows.sort(Comparator.comparing((Map<String, Object> r) -> (String) r.get("fecha_hora")).reversed());
        return rows.size() > MAX_ROWS ? rows.subList(0, MAX_ROWS) : rows;
    }

    public List<Map<String, Object>> resumenDiario(String owner) {
        Map<List<Object>, Long> totals = bloqueos(owner).stream().collect(Collectors.groupingBy(
            r -> List.of(r.get("fecha"), r.get("conexion_id"), r.get("conexion"), r.get("regla"), r.get("categoria")), LinkedHashMap::new, Collectors.counting()));
        return totals.entrySet().stream()
            .sorted(Comparator.comparing((Map.Entry<List<Object>, Long> e) -> (String) e.getKey().get(0))
                .thenComparing(e -> (Long) e.getKey().get(1)).thenComparing(e -> (String) e.getKey().get(3)))
            .map(e -> row("fecha", e.getKey().get(0), "conexion_id", e.getKey().get(1), "conexion", e.getKey().get(2),
                "regla", e.getKey().get(3), "categoria", e.getKey().get(4), "total", e.getValue())).toList();
    }

    public List<Map<String, Object>> actividad(String owner) {
        // Solo la acción y la fecha: los detalles de la bitácora pueden contener datos sensibles.
        return jdbc.query("SELECT timestamp, action FROM audit_logs WHERE username=? ORDER BY id DESC LIMIT " + MAX_ROWS,
            (rs, n) -> row("fecha_hora", rs.getTimestamp(1).toLocalDateTime().toString(), "fecha", rs.getTimestamp(1).toLocalDateTime().toLocalDate().toString(),
                "accion", rs.getString(2)), owner);
    }

    public List<Map<String, Object>> cuarentena(String owner) {
        try {
            return threats.listThreats(owner).stream().map(t -> row("conexion_id", t.getClientDatabaseId(), "tabla", t.getTableName(),
                "columna", t.getColumnName(), "registro", t.getRecordPk(), "tipo_amenaza", t.getThreatType(), "hash_sha256", t.getFileHash(),
                "en_cuarentena", t.isQuarantined(), "detectado", t.getDetectedAt() == null ? null : t.getDetectedAt().toString())).toList();
        } catch (RuntimeException error) {
            // Una base cliente caída no debe romper la actualización completa del informe.
            log.warn("Reporte de cuarentena no disponible para {}: {}", owner, error.getMessage());
            return List.of();
        }
    }

    static String category(String rule) {
        return switch (rule) {
            case "TAUTOLOGIA_OR", "UNION_NO_PERMITIDO" -> "Inyección SQL";
            case "ESCRITURA_SIN_FILTRO", "ESCRITURA_CATALOGO_NO_PERMITIDA", "CREACION_NO_PERMITIDA" -> "Escritura peligrosa";
            case "FUNCION_PELIGROSA", "CAMBIO_SEGURIDAD_NO_PERMITIDO" -> "Escalada / sistema";
            case "OPERACION_NO_PERMITIDA", "PROTOCOLO_NO_PERMITIDO", "INICIO_NO_PERMITIDO" -> "Operación no permitida";
            default -> "Otros";
        };
    }

    static Connection matchConnection(JsonNode event, List<Connection> mine, Set<String> internal) {
        String database = event.path("database").asText();
        boolean external = event.has("connectionId");
        long id = event.path("connectionId").asLong(-1);
        for (Connection c : mine) {
            if (!c.name().equals(database)) continue;
            if (external && c.proxyPort() != null && c.id() == id) return c;
            if (!external && c.proxyPort() == null && c.protectedByProxy(internal)) return c;
        }
        return null;
    }

    List<JsonNode> readEvents() {
        if (eventsDir == null || eventsDir.isBlank()) return List.of();
        Path dir = Path.of(eventsDir);
        List<Path> files = List.of(dir.resolve("blocked.previous.jsonl"), dir.resolve("blocked.jsonl"));
        StringBuilder signature = new StringBuilder();
        for (Path f : files) {
            try { if (Files.exists(f)) signature.append(f.getFileName()).append(Files.size(f)).append(Files.getLastModifiedTime(f).toMillis()); }
            catch (Exception ignored) { signature.append("?"); }
        }
        EventCache current = cache;
        if (current.signature().contentEquals(signature)) return current.events();
        List<JsonNode> events = new ArrayList<>();
        for (Path f : files) {
            if (!Files.exists(f)) continue;
            try {
                for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                    try { JsonNode node = mapper.readTree(line); if (node != null && node.isObject()) events.add(node); }
                    catch (Exception ignored) { /* línea incompleta: se ignora */ }
                }
            } catch (Exception error) { log.warn("No se pudo leer {}: {}", f, error.getMessage()); }
        }
        EventCache fresh = new EventCache(signature.toString(), List.copyOf(events));
        cache = fresh;
        log.debug("Caché de eventos del proxy renovada: {} eventos", events.size());
        return fresh.events();
    }

    private static Map<String, Object> row(Object... pairs) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) row.put((String) pairs[i], pairs[i + 1]);
        return row;
    }
}
