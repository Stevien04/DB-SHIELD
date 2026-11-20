package com.dbshield.infrastructure.notification;

import com.dbshield.application.port.out.SecurityAlertPort;
import com.dbshield.domain.model.SecurityAlert;
import com.dbshield.infrastructure.adapter.out.telegram.TelegramAlertAdapter;
import com.dbshield.infrastructure.adapter.out.telegram.TelegramSettings;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import com.dbshield.domain.model.Threat;
import com.dbshield.infrastructure.observability.SecurityAlertFactory;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Punto de entrada de todas las alertas de seguridad. Resuelve los destinatarios en el
 * backend ({@link NotificationRecipientPolicy}) y delega el envío al adaptador de Telegram.
 * Nunca lanza excepciones: una falla de notificación no interrumpe la operación principal.
 */
@Slf4j
@Primary
@Component
@RequiredArgsConstructor
public class TelegramNotificationDispatcher implements SecurityAlertPort {
    private final TelegramAlertAdapter telegram;
    private final TelegramSettings settings;
    private final TelegramDirectory directory;
    private final NotificationHistory history;
    private final Set<String> notifiedQuarantine = ConcurrentHashMap.newKeySet();

    @Override
    public void notify(SecurityAlert alert) {
        if (alert == null) return;
        dispatch(alert, UUID.randomUUID().toString());
    }

    /**
     * Avisa a los responsables de cada registro nuevo en cuarentena, una sola vez por registro.
     * Se invoca al listar amenazas; los errores solo se registran.
     */
    public void notifyQuarantined(List<Threat> threats) {
        if (threats == null || threats.isEmpty() || !settings.botConfigured()) return;
        for (Threat threat : threats) {
            if (!threat.isQuarantined() || threat.getClientDatabaseId() == null) continue;
            String eventId = "CUARENTENA:" + threat.getClientDatabaseId() + ":" + threat.getRecordPk();
            if (eventId.length() > 120 || notifiedQuarantine.contains(eventId)) continue;
            try {
                if (history.alreadyNotified(eventId)) { remember(eventId); continue; }
                remember(eventId);
                dispatch(SecurityAlertFactory.quarantined(threat, directory.connectionName(threat.getClientDatabaseId())), eventId);
            } catch (RuntimeException error) {
                log.warn("No se pudo notificar el registro en cuarentena: {}", error.getMessage());
            }
        }
    }

    private void remember(String eventId) {
        if (notifiedQuarantine.size() > 10_000) notifiedQuarantine.clear();
        notifiedQuarantine.add(eventId);
    }

    /** Envía con un identificador de evento estable (por ejemplo, para no repetir avisos). */
    public void dispatch(SecurityAlert alert, String eventId) {
        if (!settings.botConfigured()) { telegram.notify(alert); return; } // solo contabiliza "disabled"
        List<NotificationRecipientPolicy.Target> targets;
        try {
            targets = NotificationRecipientPolicy.resolve(alert, directory);
        } catch (RuntimeException lookupError) {
            // Sin datos fiables de destinatarios: escalamiento seguro al administrador.
            log.warn("No se pudieron resolver destinatarios de {}; se notifica al administrador: {}", alert.type(), lookupError.getMessage());
            telegram.notify(alert);
            return;
        }
        for (NotificationRecipientPolicy.Target target : targets) {
            try {
                telegram.deliver(new TelegramAlertAdapter.Delivery(target.chatId(), target.username(), target.admin(), eventId), alert);
            } catch (RuntimeException error) {
                log.warn("No se pudo encolar la alerta {} para un destinatario: {}", alert.type(), error.getMessage());
            }
        }
    }
}
