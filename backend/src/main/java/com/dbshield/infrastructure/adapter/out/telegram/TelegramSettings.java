package com.dbshield.infrastructure.adapter.out.telegram;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.ZoneId;

/**
 * Configuración de la integración con Telegram. Se lee de variables de entorno
 * (ver .env.example). Si falta el token o el chat, la integración queda desactivada
 * y DB-Shield sigue funcionando con normalidad.
 */
@Component
public class TelegramSettings {
    private final boolean enabledFlag;
    private final String botToken;
    private final String chatId;
    private final String apiBaseUrl;
    private final Duration cooldown;
    private final boolean commandsEnabled;
    private final ZoneId zone;
    private final String botUsername;

    public TelegramSettings(boolean enabledFlag, String botToken, String chatId, String apiBaseUrl,
                            long cooldownSeconds, boolean commandsEnabled, String zone) {
        this(enabledFlag, botToken, chatId, apiBaseUrl, cooldownSeconds, commandsEnabled, zone, "");
    }

    @org.springframework.beans.factory.annotation.Autowired
    public TelegramSettings(
            @Value("${dbshield.telegram.enabled:true}") boolean enabledFlag,
            @Value("${dbshield.telegram.bot-token:}") String botToken,
            @Value("${dbshield.telegram.chat-id:}") String chatId,
            @Value("${dbshield.telegram.api-base-url:https://api.telegram.org}") String apiBaseUrl,
            @Value("${dbshield.telegram.cooldown-seconds:60}") long cooldownSeconds,
            @Value("${dbshield.telegram.commands-enabled:true}") boolean commandsEnabled,
            @Value("${dbshield.telegram.zone:America/Lima}") String zone,
            @Value("${dbshield.telegram.bot-username:}") String botUsername) {
        String name = botUsername == null ? "" : botUsername.trim();
        this.botUsername = name.startsWith("@") ? name.substring(1) : name;
        this.enabledFlag = enabledFlag;
        this.botToken = botToken == null ? "" : botToken.trim();
        this.chatId = chatId == null ? "" : chatId.trim();
        String base = apiBaseUrl == null || apiBaseUrl.isBlank() ? "https://api.telegram.org" : apiBaseUrl.trim();
        this.apiBaseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        this.cooldown = Duration.ofSeconds(Math.max(0, cooldownSeconds));
        this.commandsEnabled = commandsEnabled;
        this.zone = ZoneId.of(zone == null || zone.isBlank() ? "America/Lima" : zone.trim());
    }

    /** Activa solo si el interruptor está encendido y hay token y chat configurados. */
    public boolean isEnabled() { return enabledFlag && !botToken.isEmpty() && !chatId.isEmpty(); }

    /** Explica por qué la integración no está activa (para el panel y los logs). */
    public String disabledReason() {
        if (!enabledFlag) return "Desactivada con DBSHIELD_TELEGRAM_ENABLED=false";
        if (botToken.isEmpty()) return "Falta TELEGRAM_BOT_TOKEN";
        if (chatId.isEmpty()) return "Falta TELEGRAM_CHAT_ID";
        return null;
    }

    public String botToken() { return botToken; }
    public String chatId() { return chatId; }
    public String apiBaseUrl() { return apiBaseUrl; }
    public Duration cooldown() { return cooldown; }
    public boolean commandsEnabled() { return commandsEnabled && isEnabled(); }
    public ZoneId zone() { return zone; }

    /** Bot oficial disponible para avisos personales (no exige el chat administrativo). */
    public boolean botConfigured() { return enabledFlag && !botToken.isEmpty(); }

    /** La lectura de mensajes del bot (comandos y vinculación de usuarios) usa long polling. */
    public boolean pollingEnabled() { return commandsEnabled && botConfigured(); }

    /** Nombre público del bot (TELEGRAM_BOT_USERNAME); si está vacío se consulta a Telegram con getMe. */
    public String botUsername() { return botUsername; }

    /** Muestra solo los últimos dígitos del chat para no exponerlo completo en el panel. */
    public String maskedChatId() {
        if (chatId.isEmpty()) return null;
        return chatId.length() <= 4 ? "****" : "****" + chatId.substring(chatId.length() - 4);
    }
}
