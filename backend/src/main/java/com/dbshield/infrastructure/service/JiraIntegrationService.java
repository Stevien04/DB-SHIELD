package com.dbshield.infrastructure.service;

import com.dbshield.application.port.out.AuditPort;
import com.dbshield.application.port.out.IssueTrackerPort;
import com.dbshield.application.port.out.OperationalHealthPort;
import com.dbshield.application.port.out.SecretCipherPort;
import com.dbshield.domain.model.Threat;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import jakarta.annotation.PreDestroy;
import java.sql.Timestamp;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Integración con Jira Cloud. Cada usuario conecta su sitio y proyecto; DB-Shield crea una incidencia por cada
 * patrón de ataque bloqueado por el proxy (agrupado por base + regla + origen) y por cada registro en cuarentena,
 * y la cierra cuando el DBA restaura o depura el registro. Solo hay tráfico saliente hacia *.atlassian.net.
 */
@Service @Slf4j
public class JiraIntegrationService {
    static final Pattern SITE = Pattern.compile("[a-z0-9][a-z0-9-]{0,62}\\.atlassian\\.net");
    static final Pattern PROJECT = Pattern.compile("[A-Z][A-Z0-9_]{1,9}");
    static final Pattern EMAIL = Pattern.compile("[^@\\s]{1,100}@[^@\\s]{1,100}\\.[^@\\s]{2,20}");
    static final int MAX_TICKETS_POR_CICLO = 25;
    static final Duration REUSO_TICKET = Duration.ofHours(24);
    static final ZoneId ZONA = ZoneId.of("America/Lima");
    static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");

    private final JdbcTemplate jdbc;
    private final ReportService reports;
    private final IssueTrackerPort jira;
    private final SecretCipherPort cipher;
    private final AuditPort audit;
    private final OperationalHealthPort health;
    private final AtomicInteger cycles = new AtomicInteger();
    static final int CICLOS_SALUD = 5;   // chequeo de fallas cada 5 minutos
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "jira-sync"); t.setDaemon(true); return t; });
    private final AtomicBoolean polling = new AtomicBoolean(false);

    public JiraIntegrationService(JdbcTemplate jdbc, ReportService reports, IssueTrackerPort jira, SecretCipherPort cipher, AuditPort audit, OperationalHealthPort health) {
        this.jdbc = jdbc; this.reports = reports; this.jira = jira; this.cipher = cipher; this.audit = audit; this.health = health;
    }
    @PreDestroy void stop() { worker.shutdownNow(); }

    record Config(String owner, IssueTrackerPort.Target target, boolean attacks, boolean quarantine, boolean failures, OffsetDateTime watermark) {}
    record Group(String key, long connectionId, String connection, String rule, String category, String origin, String dbUser,
                 List<OffsetDateTime> times, String sample) {}

    // ---------- Validación ----------
    public static String normalizeSite(String raw) {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        s = s.replaceFirst("^https?://", "");
        int slash = s.indexOf('/'); if (slash >= 0) s = s.substring(0, slash);
        if (!SITE.matcher(s).matches()) throw bad("El sitio debe ser de Jira Cloud, por ejemplo: tugrupo.atlassian.net");
        return "https://" + s;
    }
    static String normalizeProject(String raw) {
        String p = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (!PROJECT.matcher(p).matches()) throw bad("La clave del proyecto debe tener 2 a 10 letras o números en mayúscula (por ejemplo SEC).");
        return p;
    }
    static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }

    // ---------- Configuración ----------
    public Map<String, Object> status(String owner) {
        var rows = jdbc.queryForList("SELECT sitio,correo,proyecto,tipo_issue_nombre,activo,eventos_ataques,eventos_cuarentena,eventos_fallas,asignado_correo,asignado_nombre,ultimo_ok,ultimo_error,actualizado FROM sistema.jira_config WHERE propietario=?", owner);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("configurado", !rows.isEmpty());
        if (!rows.isEmpty()) out.putAll(rows.getFirst());
        out.put("tickets", jdbc.queryForList("SELECT clave_jira,tipo,titulo,repeticiones,estado,motivo_cierre,creado,actualizado FROM sistema.jira_tickets WHERE propietario=? ORDER BY actualizado DESC LIMIT 15", owner));
        return out;
    }

    public Map<String, Object> save(String owner, String rawSite, String email, String token, String rawProject, boolean attacks, boolean quarantine, boolean failures, String assigneeEmail, boolean active) {
        String site = normalizeSite(rawSite);
        String project = normalizeProject(rawProject);
        String mail = email == null ? "" : email.trim();
        if (!EMAIL.matcher(mail).matches()) throw bad("Correo de Atlassian no válido.");
        String secret = token == null ? "" : token.trim();
        if (secret.isEmpty()) {
            var existing = jdbc.queryForList("SELECT token_cifrado FROM sistema.jira_config WHERE propietario=?", String.class, owner);
            if (existing.isEmpty()) throw bad("Pega tu token de API de Atlassian.");
            secret = cipher.decrypt(existing.getFirst());
        } else if (secret.length() < 20 || secret.length() > 400 || secret.chars().anyMatch(Character::isWhitespace)) throw bad("El token de API no tiene un formato válido.");

        Map<String, String> verified;
        try { verified = jira.verify(site, mail, secret, project); }
        catch (IllegalStateException error) { throw bad(error.getMessage()); }

        String assignee = assigneeEmail == null ? "" : assigneeEmail.trim();
        String assigneeId = null, assigneeName = null;
        if (!assignee.isEmpty()) {
            if (!EMAIL.matcher(assignee).matches()) throw bad("El correo para asignar tickets no es válido.");
            Optional<Map<String, String>> found;
            try { found = jira.findAssignee(new IssueTrackerPort.Target(site, mail, secret, project, verified.get("issueTypeId"), null), assignee); }
            catch (IllegalStateException error) { throw bad(error.getMessage()); }
            if (found.isEmpty()) throw bad("No hay un usuario con el correo " + assignee + " que pueda recibir tickets en el proyecto " + project + ". Invítalo al proyecto en Jira o deja el campo vacío.");
            assigneeId = found.get().get("accountId"); assigneeName = found.get().get("nombre");
        }

        boolean wasActive = Boolean.TRUE.equals(jdbc.query("SELECT activo FROM sistema.jira_config WHERE propietario=?", rs -> rs.next() ? rs.getBoolean(1) : null, owner));
        jdbc.update("""
            INSERT INTO sistema.jira_config(propietario,sitio,correo,token_cifrado,proyecto,tipo_issue_id,tipo_issue_nombre,activo,eventos_ataques,eventos_cuarentena,eventos_fallas,asignado_correo,asignado_id,asignado_nombre,ultimo_evento,ultimo_error)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP,NULL)
            ON CONFLICT (propietario) DO UPDATE SET sitio=EXCLUDED.sitio, correo=EXCLUDED.correo, token_cifrado=EXCLUDED.token_cifrado,
              proyecto=EXCLUDED.proyecto, tipo_issue_id=EXCLUDED.tipo_issue_id, tipo_issue_nombre=EXCLUDED.tipo_issue_nombre,
              activo=EXCLUDED.activo, eventos_ataques=EXCLUDED.eventos_ataques, eventos_cuarentena=EXCLUDED.eventos_cuarentena,
              eventos_fallas=EXCLUDED.eventos_fallas, asignado_correo=EXCLUDED.asignado_correo, asignado_id=EXCLUDED.asignado_id, asignado_nombre=EXCLUDED.asignado_nombre,
              ultimo_evento=CASE WHEN ? THEN sistema.jira_config.ultimo_evento ELSE CURRENT_TIMESTAMP END, ultimo_error=NULL, actualizado=CURRENT_TIMESTAMP
            """, owner, site, mail, cipher.encrypt(secret), project, verified.get("issueTypeId"), verified.get("issueTypeName"), active, attacks, quarantine, failures, assignee.isEmpty() ? null : assignee, assigneeId, assigneeName, wasActive && active);
        audit.logAdminAction(owner, "JIRA_CONFIGURED", "Jira conectado: " + site + " proyecto " + project);
        Map<String, Object> out = new LinkedHashMap<>(verified);
        out.remove("issueTypeId");
        out.put("message", "Conectado a Jira como " + verified.get("usuario") + " (proyecto " + verified.get("proyecto") + ")."
            + (assigneeName == null ? "" : " Los tickets se asignarán a " + assigneeName + "."));
        return out;
    }

    public void delete(String owner) {
        if (jdbc.update("DELETE FROM sistema.jira_config WHERE propietario=?", owner) == 1)
            audit.logAdminAction(owner, "JIRA_DISCONNECTED", "Integración con Jira eliminada");
    }

    public Map<String, Object> sendTest(String owner) {
        Config c = config(owner).orElseThrow(() -> bad("Primero conecta tu Jira."));
        String key;
        try {
            key = jira.createIssue(c.target(), "[DB-Shield] Prueba de integración",
                List.of("Este ticket confirma que DB-Shield puede crear incidencias en este proyecto.",
                        "Generado el " + HORA.format(ZonedDateTime.now(ZONA)) + " (hora de Lima). Puedes cerrarlo o eliminarlo."),
                null, List.of("db-shield", "prueba"));
        } catch (IllegalStateException error) { throw bad(error.getMessage()); }
        record(owner, key, "PRUEBA", "PRUEBA:" + key, "[DB-Shield] Prueba de integración", 1);
        return Map.of("key", key, "url", c.target().site() + "/browse/" + key);
    }

    Optional<Config> config(String owner) {
        var list = jdbc.query("SELECT propietario,sitio,correo,token_cifrado,proyecto,tipo_issue_id,eventos_ataques,eventos_cuarentena,eventos_fallas,ultimo_evento,asignado_id FROM sistema.jira_config WHERE propietario=? AND activo=true",
            (rs, n) -> new Config(rs.getString(1), new IssueTrackerPort.Target(rs.getString(2), rs.getString(3), cipher.decrypt(rs.getString(4)), rs.getString(5), rs.getString(6), rs.getString(11)),
                rs.getBoolean(7), rs.getBoolean(8), rs.getBoolean(9), rs.getObject(10, OffsetDateTime.class)), owner);
        return list.stream().findFirst();
    }

    // ---------- Ataques bloqueados por el proxy ----------
    @Scheduled(fixedDelay = 60_000, initialDelay = 45_000)
    public void schedulePoll() {
        // Se ejecuta en un hilo propio para no bloquear el planificador compartido (rutas del proxy).
        if (polling.compareAndSet(false, true)) worker.submit(() -> { try { pollAll(); } finally { polling.set(false); } });
    }

    void pollAll() {
        boolean healthDue = cycles.getAndIncrement() % CICLOS_SALUD == 0;
        List<String> owners = jdbc.queryForList("SELECT propietario FROM sistema.jira_config WHERE activo=true AND (eventos_ataques=true OR eventos_fallas=true)", String.class);
        for (String owner : owners) {
            try {
                Optional<Config> cfg = config(owner);
                if (cfg.isEmpty()) continue;
                if (cfg.get().attacks()) processAttacks(cfg.get());
                if (cfg.get().failures() && healthDue) processHealth(cfg.get());
            } catch (Exception error) { fail(owner, error); }
        }
    }

    static Map<String, Group> groupNewAttacks(List<Map<String, Object>> rows, OffsetDateTime watermark) {
        Map<String, Group> groups = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            OffsetDateTime at;
            try { at = OffsetDateTime.parse(String.valueOf(r.get("fecha_hora"))); } catch (Exception e) { continue; }
            if (!at.isAfter(watermark)) continue;
            long connectionId = r.get("conexion_id") instanceof Number n ? n.longValue() : -1;
            String rule = String.valueOf(r.get("regla")), origin = String.valueOf(r.getOrDefault("origen", ""));
            String key = "ATAQUE:" + connectionId + ":" + rule + ":" + origin;
            groups.computeIfAbsent(key, k -> new Group(k, connectionId, String.valueOf(r.get("conexion")), rule, String.valueOf(r.get("categoria")),
                origin, String.valueOf(r.getOrDefault("usuario_bd", "")), new ArrayList<>(), String.valueOf(r.getOrDefault("muestra", "")))).times().add(at);
        }
        groups.values().forEach(g -> g.times().sort(Comparator.naturalOrder()));
        return groups;
    }

    static String priorityFor(String category) {
        if (category == null) return "3";
        if (category.startsWith("Escalada")) return "1";
        if (category.startsWith("Inyección") || category.startsWith("Escritura")) return "2";
        return "3";
    }

    void processAttacks(Config c) {
        Map<String, Group> groups = groupNewAttacks(reports.bloqueos(c.owner()), c.watermark());
        if (groups.isEmpty()) { ok(c.owner(), null); return; }
        OffsetDateTime newest = c.watermark();
        int created = 0;
        for (Group g : groups.values()) {
            OffsetDateTime last = g.times().getLast();
            String when = HORA.format(last.atZoneSameInstant(ZONA));
            var open = openTicket(c.owner(), g.key());
            if (open.isPresent() && !jira.isDone(c.target(), open.get())) {
                jira.comment(c.target(), open.get(), "+" + g.times().size() + " bloqueo(s) más de " + g.rule() + " desde " + blankDash(g.origin()) + ". Último: " + when + " (hora de Lima).");
                jdbc.update("UPDATE sistema.jira_tickets SET repeticiones=repeticiones+?, actualizado=CURRENT_TIMESTAMP WHERE propietario=? AND clave_jira=?", g.times().size(), c.owner(), open.get());
            } else {
                open.ifPresent(k -> closeLocal(c.owner(), k, "CERRADO_EN_JIRA"));
                if (created >= MAX_TICKETS_POR_CICLO) { log.warn("jira usuario={} limite de tickets por ciclo alcanzado", c.owner()); continue; }
                String title = "[DB-Shield] " + g.category() + " bloqueado en " + g.connection();
                List<String> description = List.of(
                    "DB-Shield bloqueó un ataque contra la base \"" + g.connection() + "\".",
                    "Categoría: " + g.category() + " · Regla: " + g.rule(),
                    "Origen: " + blankDash(g.origin()) + " · Usuario de BD: " + blankDash(g.dbUser()),
                    "Primera detección: " + HORA.format(g.times().getFirst().atZoneSameInstant(ZONA)) + " · Última: " + when + " (hora de Lima)",
                    "Bloqueos en este ciclo: " + g.times().size() + ". Las repeticiones se agregarán como comentarios mientras el ticket siga abierto.",
                    "Revisa el detalle en DB-Shield: Reportes / DAM Monitor.");
                String key = jira.createIssue(c.target(), title, description, priorityFor(g.category()),
                    List.of("db-shield", "ataque-bloqueado", g.rule().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "-")));
                record(c.owner(), key, "ATAQUE", g.key(), title, g.times().size());
                created++;
            }
            if (last.isAfter(newest)) newest = last;
        }
        ok(c.owner(), newest);
        log.info("jira usuario={} grupos={} tickets_nuevos={}", c.owner(), groups.size(), created);
    }

    // ---------- Fallas operativas ----------
    static String priorityForSeverity(String severity) {
        return switch (severity) { case "CRITICA" -> "1"; case "ALTA" -> "2"; default -> "3"; };
    }

    List<OperationalHealthPort.Issue> keyIssues(String owner) {
        List<OperationalHealthPort.Issue> out = new ArrayList<>();
        var rows = jdbc.queryForList("SELECT id,nombre,prefijo,alcance,vence FROM sistema.claves_api WHERE propietario=? AND activa=true AND vence < CURRENT_TIMESTAMP + INTERVAL '7 days' AND vence > CURRENT_TIMESTAMP - INTERVAL '7 days'", owner);
        for (Map<String, Object> k : rows) {
            Instant vence = ((java.util.Date) k.get("vence")).toInstant();
            boolean expired = vence.isBefore(Instant.now());
            String kind = "REPORTES".equals(k.get("alcance")) ? "de reportes (Power BI)" : "de integración";
            out.add(new OperationalHealthPort.Issue("FALLA:CLAVE:" + k.get("id"), expired ? "ALTA" : "MEDIA",
                "Clave API " + kind + " \"" + k.get("nombre") + "\" " + (expired ? "vencida" : "por vencer"),
                List.of("La clave " + k.get("prefijo") + "… " + (expired ? "venció" : "vence") + " el " + HORA.format(vence.atZone(ZONA)) + ".",
                        "Las aplicaciones o informes que la usan dejarán de funcionar. Crea una clave nueva en DB-Shield y reemplázala.")));
        }
        return out;
    }

    void processHealth(Config c) {
        List<OperationalHealthPort.Issue> issues = new ArrayList<>(health.check(c.owner()));
        issues.addAll(keyIssues(c.owner()));
        Set<String> current = new HashSet<>();
        int created = 0;
        for (OperationalHealthPort.Issue issue : issues) {
            current.add(issue.key());
            boolean open = !jdbc.queryForList("SELECT clave_jira FROM sistema.jira_tickets WHERE propietario=? AND agrupacion=? AND estado='ABIERTO'", String.class, c.owner(), issue.key()).isEmpty();
            if (open || created >= MAX_TICKETS_POR_CICLO) continue;
            List<String> description = new ArrayList<>(issue.details());
            description.add("Detectado el " + HORA.format(ZonedDateTime.now(ZONA)) + " (hora de Lima). El ticket se cerrará solo cuando DB-Shield deje de detectar la falla.");
            String title = "[DB-Shield] " + issue.title();
            String key = jira.createIssue(c.target(), title, description, priorityForSeverity(issue.severity()), List.of("db-shield", "falla-operativa"));
            record(c.owner(), key, "FALLA", issue.key(), title, 1);
            created++;
        }
        var open = jdbc.queryForList("SELECT clave_jira, agrupacion FROM sistema.jira_tickets WHERE propietario=? AND tipo='FALLA' AND estado='ABIERTO'", c.owner());
        for (Map<String, Object> t : open) {
            if (current.contains((String) t.get("agrupacion"))) continue;
            String issue = (String) t.get("clave_jira");
            jira.comment(c.target(), issue, "DB-Shield ya no detecta esta falla (" + HORA.format(ZonedDateTime.now(ZONA)) + ", hora de Lima). Ticket cerrado automáticamente.");
            jira.close(c.target(), issue);
            closeLocal(c.owner(), issue, "RECUPERADO");
        }
        ok(c.owner(), null);
    }

    // ---------- Cuarentena ----------
    public void syncThreatsAsync(String owner, List<Threat> threats) {
        if (threats == null || threats.isEmpty()) return;
        worker.submit(() -> {
            try {
                Optional<Config> cfg = config(owner);
                if (cfg.isEmpty() || !cfg.get().quarantine()) return;
                Map<Long, String> names = new HashMap<>();
                reports.conexiones(owner).forEach(c -> names.put(((Number) c.get("conexion_id")).longValue(), String.valueOf(c.get("conexion"))));
                int created = 0;
                for (Threat t : threats) {
                    if (!t.isQuarantined() || created >= MAX_TICKETS_POR_CICLO) continue;
                    String key = threatKey(t.getClientDatabaseId(), t.getRecordPk());
                    Integer existing = jdbc.queryForObject("SELECT COUNT(*) FROM sistema.jira_tickets WHERE propietario=? AND agrupacion=? AND (estado='ABIERTO' OR motivo_cierre='CERRADO_EN_JIRA')", Integer.class, owner, key);
                    if (existing != null && existing > 0) continue;
                    String base = names.getOrDefault(t.getClientDatabaseId(), "base " + t.getClientDatabaseId());
                    String title = "[DB-Shield] Registro en cuarentena en " + base + " (" + t.getTableName() + " #" + t.getRecordPk() + ")";
                    String issue = jira.createIssue(cfg.get().target(), title, List.of(
                        "DB-Shield aisló un registro sospechoso mediante cuarentena lógica.",
                        "Base: " + base + " · Tabla: " + t.getTableName() + " · Columna: " + blankDash(t.getColumnName()) + " · Registro: " + t.getRecordPk(),
                        "Amenaza: " + blankDash(t.getThreatType()) + (t.getFileHash() == null ? "" : " · SHA-256: " + t.getFileHash()),
                        "Acción requerida: revisar en DB-Shield → Cuarentena y elegir Restaurar (falso positivo) o Depurar (eliminar).",
                        "Este ticket se cerrará automáticamente al restaurar o depurar el registro."),
                        "2", List.of("db-shield", "cuarentena"));
                    record(owner, issue, "CUARENTENA", key, title, 1);
                    created++;
                }
                if (created > 0) ok(owner, null);
            } catch (Exception error) { fail(owner, error); }
        });
    }

    public void resolveThreatAsync(Long databaseId, String recordPk, String action, String actor) {
        String key = threatKey(databaseId, recordPk);
        worker.submit(() -> {
            var tickets = jdbc.queryForList("SELECT propietario, clave_jira FROM sistema.jira_tickets WHERE agrupacion=? AND estado='ABIERTO'", key);
            for (Map<String, Object> t : tickets) {
                String owner = (String) t.get("propietario"), issue = (String) t.get("clave_jira");
                try {
                    Optional<Config> cfg = config(owner);
                    if (cfg.isPresent()) {
                        String text = "RESTAURADO".equals(action)
                            ? "El DBA " + actor + " restauró el registro en DB-Shield (falso positivo). Ticket cerrado automáticamente."
                            : "El DBA " + actor + " depuró el registro en DB-Shield (amenaza eliminada de forma irreversible). Ticket cerrado automáticamente.";
                        jira.comment(cfg.get().target(), issue, text);
                        jira.close(cfg.get().target(), issue);
                    }
                    closeLocal(owner, issue, action);
                } catch (Exception error) { fail(owner, error); }
            }
        });
    }

    static String threatKey(Long databaseId, String recordPk) { return "CUARENTENA:" + databaseId + ":" + recordPk; }

    // ---------- Persistencia auxiliar ----------
    private Optional<String> openTicket(String owner, String key) {
        return jdbc.queryForList("SELECT clave_jira FROM sistema.jira_tickets WHERE propietario=? AND agrupacion=? AND estado='ABIERTO' AND actualizado > ? ORDER BY id DESC LIMIT 1",
            String.class, owner, key, Timestamp.from(Instant.now().minus(REUSO_TICKET))).stream().findFirst();
    }
    private void record(String owner, String issue, String type, String key, String title, int count) {
        jdbc.update("INSERT INTO sistema.jira_tickets(propietario,clave_jira,tipo,agrupacion,titulo,repeticiones) VALUES (?,?,?,?,?,?)",
            owner, issue, type, key.length() > 400 ? key.substring(0, 400) : key, title.length() > 255 ? title.substring(0, 255) : title, count);
    }
    private void closeLocal(String owner, String issue, String reason) {
        jdbc.update("UPDATE sistema.jira_tickets SET estado='CERRADO', motivo_cierre=?, actualizado=CURRENT_TIMESTAMP WHERE propietario=? AND clave_jira=?", reason, owner, issue);
    }
    private void ok(String owner, OffsetDateTime watermark) {
        if (watermark != null) jdbc.update("UPDATE sistema.jira_config SET ultimo_evento=?, ultimo_ok=CURRENT_TIMESTAMP, ultimo_error=NULL WHERE propietario=?", watermark, owner);
        else jdbc.update("UPDATE sistema.jira_config SET ultimo_ok=CURRENT_TIMESTAMP, ultimo_error=NULL WHERE propietario=?", owner);
    }
    private void fail(String owner, Exception error) {
        String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        log.warn("jira usuario={} error={}", owner, message);
        jdbc.update("UPDATE sistema.jira_config SET ultimo_error=? WHERE propietario=?", message.length() > 500 ? message.substring(0, 500) : message, owner);
    }
    private static String blankDash(String s) { return s == null || s.isBlank() || "null".equals(s) ? "—" : s; }
}
