package com.dbshield.infrastructure.notification;

import com.dbshield.infrastructure.adapter.out.telegram.TelegramSettings;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.*;

/** Consultas de vinculaciones y responsables de bases usadas por las notificaciones. */
@Component
@RequiredArgsConstructor
public class TelegramDirectory implements NotificationRecipientPolicy.Directory {
    private final JdbcTemplate jdbc;
    private final TelegramSettings settings;

    @Override
    public boolean isKnownUser(String username) {
        if (username == null || username.isBlank()) return false;
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE username=? AND COALESCE(is_active,true)=true", Integer.class, username);
        return n != null && n == 1;
    }

    @Override
    public List<String> responsiblesOf(long connectionId) {
        return jdbc.queryForList("""
                SELECT propietario FROM sistema.conexiones_bases_datos WHERE id=?
                UNION SELECT usuario FROM sistema.responsables_conexion WHERE conexion_id=?""", String.class, connectionId, connectionId);
    }

    @Override
    public Optional<NotificationRecipientPolicy.Link> linkOf(String username) {
        return jdbc.query("""
                SELECT v.usuario, v.chat_id, v.alertas_personales, v.alertas_bases FROM sistema.telegram_vinculos v
                JOIN users u ON u.username=v.usuario WHERE v.usuario=? AND COALESCE(u.is_active,true)=true""",
                (rs, n) -> new NotificationRecipientPolicy.Link(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getBoolean(4)), username)
                .stream().findFirst();
    }

    @Override
    public String adminChatId() { return settings.isEnabled() ? settings.chatId() : null; }

    public String connectionName(long connectionId) {
        return jdbc.queryForList("SELECT nombre FROM sistema.conexiones_bases_datos WHERE id=?", String.class, connectionId)
                .stream().findFirst().orElse("base " + connectionId);
    }

    /** Bases de las que el usuario es propietario o responsable asignado. */
    public List<Map<String, Object>> databasesOf(String username) {
        return jdbc.queryForList("""
                SELECT c.id, c.nombre, 'PROPIETARIO' AS rol FROM sistema.conexiones_bases_datos c WHERE c.propietario=?
                UNION SELECT c.id, c.nombre, 'RESPONSABLE' FROM sistema.conexiones_bases_datos c
                  JOIN sistema.responsables_conexion r ON r.conexion_id=c.id WHERE r.usuario=? AND c.propietario<>?
                ORDER BY nombre""", username, username, username);
    }

    /** Conexiones con su propietario y responsables adicionales (vista del administrador). */
    public List<Map<String, Object>> connectionsWithResponsibles() {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<Long, List<String>> extra = new HashMap<>();
        jdbc.queryForList("SELECT conexion_id, usuario FROM sistema.responsables_conexion ORDER BY usuario")
                .forEach(r -> extra.computeIfAbsent(((Number) r.get("conexion_id")).longValue(), k -> new ArrayList<>()).add((String) r.get("usuario")));
        for (Map<String, Object> c : jdbc.queryForList("SELECT id, nombre, propietario, host FROM sistema.conexiones_bases_datos ORDER BY nombre")) {
            Map<String, Object> row = new LinkedHashMap<>(c);
            row.put("responsables", extra.getOrDefault(((Number) c.get("id")).longValue(), List.of()));
            out.add(row);
        }
        return out;
    }

    /** Asigna un responsable. Devuelve false si ya estaba asignado o es el propietario. */
    public boolean assign(long connectionId, String username, String assignedBy) {
        List<String> owner = jdbc.queryForList("SELECT propietario FROM sistema.conexiones_bases_datos WHERE id=?", String.class, connectionId);
        if (owner.isEmpty()) throw new IllegalArgumentException("La conexión no existe.");
        if (!isKnownUser(username)) throw new IllegalArgumentException("El usuario no existe o está inactivo.");
        if (owner.get(0).equals(username)) return false;
        return jdbc.update("""
                INSERT INTO sistema.responsables_conexion(conexion_id, usuario, asignado_por) VALUES (?,?,?)
                ON CONFLICT (conexion_id, usuario) DO NOTHING""", connectionId, username, assignedBy) == 1;
    }

    public boolean unassign(long connectionId, String username) {
        return jdbc.update("DELETE FROM sistema.responsables_conexion WHERE conexion_id=? AND usuario=?", connectionId, username) == 1;
    }

    /** Usuarios con Telegram vinculado. El chat se muestra enmascarado. */
    public List<Map<String, Object>> linkedUsers() {
        return jdbc.query("""
                SELECT v.usuario, u.role, v.chat_id, v.telegram_usuario, v.alertas_personales, v.alertas_bases, v.vinculado
                FROM sistema.telegram_vinculos v JOIN users u ON u.username=v.usuario ORDER BY v.vinculado DESC""",
                (rs, n) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("usuario", rs.getString(1));
                    row.put("rol", rs.getString(2));
                    row.put("chat", mask(rs.getString(3)));
                    row.put("telegram_usuario", rs.getString(4));
                    row.put("alertas_personales", rs.getBoolean(5));
                    row.put("alertas_bases", rs.getBoolean(6));
                    row.put("vinculado", String.valueOf(rs.getObject(7, java.time.OffsetDateTime.class)));
                    return row;
                });
    }

    static String mask(String chatId) {
        if (chatId == null || chatId.isEmpty()) return null;
        return chatId.length() <= 4 ? "****" : "****" + chatId.substring(chatId.length() - 4);
    }
}
