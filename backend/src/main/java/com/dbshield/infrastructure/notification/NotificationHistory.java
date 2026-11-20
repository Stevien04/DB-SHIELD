package com.dbshield.infrastructure.notification;

import com.dbshield.domain.model.SecurityAlert;
import com.dbshield.infrastructure.adapter.out.telegram.TelegramAlertAdapter;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Historial de notificaciones (sistema.notificaciones_historial).
 * Nunca guarda tokens, códigos de vinculación, chats completos ni consultas SQL.
 */
@Component
@RequiredArgsConstructor
public class NotificationHistory implements TelegramAlertAdapter.DeliveryRecorder {
    static final int MAX_ERROR = 300;
    private final JdbcTemplate jdbc;

    @Override
    public long pending(TelegramAlertAdapter.Delivery delivery, SecurityAlert alert) {
        String eventId = delivery.eventId() == null ? UUID.randomUUID().toString() : delivery.eventId();
        Long id = jdbc.queryForObject("""
                INSERT INTO sistema.notificaciones_historial(evento_id, tipo, gravedad, canal, destino, destinatario, conexion_id, estado)
                VALUES (?,?,?,'TELEGRAM',?,?,?,'PENDIENTE') RETURNING id""", Long.class,
                eventId, truncate(alert.type(), 40), alert.severity().name(), delivery.admin() ? "ADMIN" : "USUARIO",
                delivery.recipient(), existingConnection(alert.connectionId()));
        return id == null ? -1 : id;
    }

    @Override
    public void result(long id, boolean sent, String error) {
        jdbc.update("UPDATE sistema.notificaciones_historial SET estado=?, error=?, actualizado=CURRENT_TIMESTAMP WHERE id=?",
                sent ? "ENVIADA" : "FALLIDA", sent ? null : truncate(error == null ? "Error desconocido" : error, MAX_ERROR), id);
    }

    /** true si ya se generó alguna notificación para este evento (evita repetir avisos de cuarentena). */
    public boolean alreadyNotified(String eventId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM sistema.notificaciones_historial WHERE evento_id=?", Integer.class, eventId);
        return n != null && n > 0;
    }

    /** Historial propio (username) o completo (username null, solo administradores). */
    public List<Map<String, Object>> list(String username, int limit) {
        int max = Math.max(1, Math.min(limit, 500));
        String where = username == null ? "" : "WHERE h.destinatario=? ";
        Object[] args = username == null ? new Object[]{max} : new Object[]{username, max};
        return jdbc.query("""
                SELECT h.id, h.evento_id, h.tipo, h.gravedad, h.canal, h.destino, h.destinatario, c.nombre, h.estado, h.error, h.creado
                FROM sistema.notificaciones_historial h LEFT JOIN sistema.conexiones_bases_datos c ON c.id=h.conexion_id
                """ + where + "ORDER BY h.creado DESC, h.id DESC LIMIT ?", (rs, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getLong(1));
            row.put("evento", rs.getString(2));
            row.put("tipo", rs.getString(3));
            row.put("gravedad", rs.getString(4));
            row.put("canal", rs.getString(5));
            row.put("destino", rs.getString(6));
            row.put("destinatario", rs.getString(7));
            row.put("base", rs.getString(8));
            row.put("estado", rs.getString(9));
            row.put("error", rs.getString(10));
            row.put("fecha", String.valueOf(rs.getObject(11, OffsetDateTime.class)));
            return row;
        }, args);
    }

    /** Registro directo (notificación de prueba enviada de forma síncrona). */
    public long recordDirect(String eventId, String type, String recipient) {
        try {
            Long id = jdbc.queryForObject("""
                    INSERT INTO sistema.notificaciones_historial(evento_id, tipo, gravedad, canal, destino, destinatario, estado)
                    VALUES (?,?,'INFO','TELEGRAM','USUARIO',?,'PENDIENTE') RETURNING id""", Long.class, eventId, type, recipient);
            return id == null ? -1 : id;
        } catch (RuntimeException error) { return -1; }
    }

    private Long existingConnection(Long id) {
        if (id == null) return null;
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM sistema.conexiones_bases_datos WHERE id=?", Integer.class, id);
        return n != null && n > 0 ? id : null;
    }

    static String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}
