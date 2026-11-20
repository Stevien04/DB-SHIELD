package com.dbshield.infrastructure.notification;

import com.dbshield.domain.model.SecurityAlert;

import java.util.*;

/**
 * Única fuente de verdad para decidir quién recibe cada alerta.
 *
 * <ul>
 *   <li>Evento personal (cuenta afectada identificada): el usuario afectado.</li>
 *   <li>Incidente en una base: el propietario y los responsables asignados.</li>
 *   <li>Incidente crítico: además, el administrador.</li>
 *   <li>Error general o usuario no identificable: el administrador (escalamiento seguro).</li>
 * </ul>
 * Los destinatarios se deduplican por chat: nadie recibe dos veces la misma alerta.
 */
public final class NotificationRecipientPolicy {

    /** Alertas que ya llegaban al administrador antes de esta mejora: se conservan. */
    static final Set<String> ADMIN_TYPES = Set.of("PROXY_BLOCKED", "LOGIN_SQL_INJECTION", "LOGIN_BRUTE_FORCE");

    /** Datos que la política necesita consultar. Implementación real: {@link TelegramDirectory}. */
    public interface Directory {
        /** true solo si la cuenta existe exactamente con ese nombre y está activa. */
        boolean isKnownUser(String username);
        /** Propietario y responsables asignados de la conexión. */
        List<String> responsiblesOf(long connectionId);
        /** Chat vinculado del usuario, si existe. */
        Optional<Link> linkOf(String username);
        /** Chat administrativo global (TELEGRAM_CHAT_ID), o null si no está configurado. */
        String adminChatId();
    }

    public record Link(String username, String chatId, boolean personalAlerts, boolean databaseAlerts) {}

    /** Destinatario resuelto. username es null para el chat administrativo. */
    public record Target(String chatId, String username, boolean admin) {}

    private NotificationRecipientPolicy() {}

    public static List<Target> resolve(SecurityAlert alert, Directory directory) {
        Map<String, Target> byChat = new LinkedHashMap<>();
        boolean admin = alert.severity() == SecurityAlert.Severity.CRITICAL || ADMIN_TYPES.contains(alert.type());
        boolean identified = false;

        if (alert.connectionId() != null) {
            // Incidente de una base: responsables (nunca quien lo provoca, que es un usuario de BD externo).
            for (String user : new LinkedHashSet<>(directory.responsiblesOf(alert.connectionId()))) {
                identified = true;
                Optional<Link> link = directory.linkOf(user);
                if (link.isPresent() && link.get().databaseAlerts())
                    byChat.putIfAbsent(link.get().chatId(), new Target(link.get().chatId(), user, false));
            }
        } else if (alert.subjectUser() != null && directory.isKnownUser(alert.subjectUser())) {
            // Evento personal de una cuenta identificada con certeza.
            identified = true;
            Optional<Link> link = directory.linkOf(alert.subjectUser());
            if (link.isPresent() && link.get().personalAlerts())
                byChat.putIfAbsent(link.get().chatId(), new Target(link.get().chatId(), alert.subjectUser(), false));
        }

        // Sin destinatario identificable de forma fiable (o error general): escalamiento al administrador.
        if (!identified) admin = true;
        String adminChat = directory.adminChatId();
        if (admin && adminChat != null && !adminChat.isBlank()) {
            // Si un responsable usa el mismo chat que el administrador, recibe una sola copia (la administrativa).
            Map<String, Target> ordered = new LinkedHashMap<>();
            ordered.put(adminChat, new Target(adminChat, null, true));
            byChat.forEach(ordered::putIfAbsent);
            byChat = ordered;
        }
        return List.copyOf(byChat.values());
    }
}
