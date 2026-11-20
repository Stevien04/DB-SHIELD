package com.dbshield.infrastructure.adapter.out.telegram;

import com.dbshield.infrastructure.adapter.out.persistence.AuditLogRepository;
import com.dbshield.infrastructure.adapter.out.persistence.ProxyHistoryRepository;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Locale;

/**
 * Parte bidireccional de la integración: el administrador puede escribirle al bot
 * /estado o /ayuda y DB-Shield responde con datos reales. Solo atiende al chat
 * configurado en TELEGRAM_CHAT_ID; los mensajes de otros chats se ignoran.
 */
@Slf4j
@Component
public class TelegramCommandListener implements SmartLifecycle {
    static final int POLL_TIMEOUT_SECONDS = 25;

    private final TelegramSettings settings;
    private final TelegramClient client;
    private final TelegramAlertAdapter alerts;
    private final ProxyHistoryRepository proxyHistory;
    private final AuditLogRepository auditLogs;
    private final LinkHandler linking;
    private volatile boolean running;
    private volatile Thread worker;
    private long offset;

    /** Vinculación de usuarios por enlace profundo (/start &lt;código&gt;). */
    public interface LinkHandler {
        /** Devuelve el mensaje HTML de respuesta para el chat. Nunca registra el código. */
        String link(String code, String chatId, String telegramUser, String chatType);
    }

    public TelegramCommandListener(TelegramSettings settings, TelegramClient client, TelegramAlertAdapter alerts,
                                   ProxyHistoryRepository proxyHistory, AuditLogRepository auditLogs) {
        this(settings, client, alerts, proxyHistory, auditLogs, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public TelegramCommandListener(TelegramSettings settings, TelegramClient client, TelegramAlertAdapter alerts,
                                   ProxyHistoryRepository proxyHistory, AuditLogRepository auditLogs,
                                   @org.springframework.lang.Nullable LinkHandler linking) {
        this.settings = settings;
        this.client = client;
        this.alerts = alerts;
        this.proxyHistory = proxyHistory;
        this.auditLogs = auditLogs;
        this.linking = linking;
    }

    @Override
    public void start() {
        if (!settings.pollingEnabled() || running) return;
        running = true;
        Thread thread = new Thread(this::pollLoop, "telegram-commands");
        thread.setDaemon(true);
        worker = thread;
        thread.start();
    }

    @Override
    public void stop() {
        running = false;
        Thread thread = worker;
        if (thread != null) thread.interrupt();
    }

    @Override
    public boolean isRunning() { return running; }

    private void pollLoop() {
        skipOldMessages();
        while (running) {
            try {
                JsonNode updates = client.getUpdates(offset, POLL_TIMEOUT_SECONDS);
                for (JsonNode update : updates) {
                    offset = Math.max(offset, update.path("update_id").asLong() + 1);
                    handle(update.path("message"));
                }
            } catch (TelegramClient.TelegramException error) {
                if (!running) return;
                long wait = switch (error.errorCode()) {
                    case 401, 404 -> 300;   // token inválido: no saturar la API
                    case 409 -> 30;         // otro proceso o webhook usa el mismo bot
                    default -> 5;
                };
                log.warn("Lectura de comandos Telegram falló, reintento en {} s: {}", wait, error.getMessage());
                if (!sleep(Duration.ofSeconds(wait))) return;
            } catch (RuntimeException unexpected) {
                log.error("Error procesando comando Telegram", unexpected);
                if (!sleep(Duration.ofSeconds(5))) return;
            }
        }
    }

    /** Al arrancar se descartan mensajes antiguos para no responder comandos viejos. */
    private void skipOldMessages() {
        try {
            JsonNode last = client.getUpdates(-1, 0);
            for (JsonNode update : last) offset = Math.max(offset, update.path("update_id").asLong() + 1);
        } catch (TelegramClient.TelegramException error) {
            log.warn("No se pudo sincronizar comandos pendientes de Telegram: {}", error.getMessage());
        }
    }

    void handle(JsonNode message) {
        if (message == null || message.isMissingNode()) return;
        String chat = message.path("chat").path("id").asText("");
        String text = message.path("text").asText("").trim();
        String[] parts = text.split("\\s+", 2);
        String command = parts[0].toLowerCase(Locale.ROOT);
        int at = command.indexOf('@');
        if (at > 0) command = command.substring(0, at);
        if ("/start".equals(command) && parts.length == 2 && linking != null) {
            // Enlace profundo de vinculación: válido desde cualquier chat privado; el backend valida el código.
            String reply;
            try {
                reply = linking.link(parts[1].trim(), chat, message.path("from").path("username").asText(""),
                        message.path("chat").path("type").asText(""));
            } catch (RuntimeException error) {
                log.warn("Error al vincular un chat de Telegram: {}", error.getClass().getSimpleName());
                reply = "⚠️ No se pudo completar la vinculación. Inténtalo de nuevo en unos minutos.";
            }
            alerts.replyTo(chat, reply);
            return;
        }
        if (!settings.chatId().equals(chat)) {
            if ("/start".equals(command) && linking != null)
                alerts.replyTo(chat, "🛡️ <b>DB-Shield</b>\nPara recibir tus alertas, inicia sesión en DB-Shield, entra a "
                        + "<b>Notificaciones → Telegram</b> y pulsa <b>Conectar mi Telegram</b>.");
            else log.info("Comando Telegram ignorado: proviene de un chat no autorizado");
            return;
        }
        if (!text.startsWith("/")) return;
        switch (command) {
            case "/start", "/ayuda", "/help" -> alerts.reply(help());
            case "/estado", "/status" -> alerts.reply(statusReport());
            default -> alerts.reply("Comando no reconocido. Escribe /ayuda para ver las opciones.");
        }
    }

    static String help() {
        return """
                🛡️ <b>DB-Shield · Bot de alertas</b>
                Te avisaré cuando DB-Shield bloquee una consulta peligrosa o detecte un ataque al login.

                <b>Comandos</b>
                /estado – resumen de seguridad de las últimas 24 horas
                /ayuda – muestra este mensaje""";
    }

    String statusReport() {
        Instant since = Instant.now().minus(Duration.ofHours(24));
        LocalDateTime sinceUtc = LocalDateTime.ofInstant(since, ZoneOffset.UTC);
        long blocked = proxyHistory.countByDecisionAndTimestampAfter("blocked", since);
        long allowed = proxyHistory.countByDecisionAndTimestampAfter("allowed", since);
        long failedLogins = auditLogs.countByActionAndTimestampAfter("LOGIN_FAILED", sinceUtc);
        long uptimeMinutes = ManagementFactory.getRuntimeMXBean().getUptime() / 60000;
        return "📊 <b>DB-Shield · Estado</b>\n"
                + "Backend: <b>activo</b> (" + uptimeMinutes + " min)\n\n"
                + "<b>Últimas 24 horas</b>\n"
                + "⛔ Consultas bloqueadas: <b>" + blocked + "</b>\n"
                + "✅ Consultas permitidas: <b>" + allowed + "</b>\n"
                + "🔑 Logins fallidos: <b>" + failedLogins + "</b>\n"
                + "📨 Alertas enviadas desde el arranque: <b>" + alerts.sentCount() + "</b>\n\n"
                + "🕒 " + TelegramMessageFormatter.time(Instant.now(), settings.zone());
    }

    private boolean sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
            return running;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
