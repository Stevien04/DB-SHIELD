package com.dbshield.infrastructure.notification;

import com.dbshield.application.port.out.AuditPort;
import com.dbshield.domain.model.SecurityAlert;
import com.dbshield.infrastructure.adapter.out.telegram.TelegramAlertAdapter;
import com.dbshield.infrastructure.adapter.out.telegram.TelegramClient;
import com.dbshield.infrastructure.adapter.out.telegram.TelegramMessageFormatter;
import com.dbshield.infrastructure.adapter.out.telegram.TelegramSettings;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Vinculación de la cuenta de Telegram de cada usuario con el bot oficial de DB-Shield.
 *
 * <p>Flujo: el usuario autenticado pide un código → abre t.me/&lt;bot&gt;?start=&lt;código&gt; →
 * Telegram envía "/start &lt;código&gt;" desde su chat privado → el backend valida el código
 * (existe, no expiró, no se usó) y guarda el chat verificado. El usuario nunca escribe un Chat ID,
 * por lo que no puede vincular el chat de otra persona.</p>
 */
@Slf4j
@Service
public class TelegramLinkService implements com.dbshield.infrastructure.adapter.out.telegram.TelegramCommandListener.LinkHandler {
    static final Duration CODE_TTL = Duration.ofMinutes(10);
    static final Pattern CODE_FORMAT = Pattern.compile("^[A-Za-z0-9_-]{32,64}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    public enum LinkResult { LINKED, INVALID_CODE, CHAT_IN_USE, NOT_PRIVATE }
    public record Outcome(LinkResult result, String username) {}
    public record Code(String code, Instant expiresAt, String deepLink, String botUsername) {}

    private final JdbcTemplate jdbc;
    private final TelegramSettings settings;
    private final TelegramClient client;
    private final TelegramAlertAdapter telegram;
    private final TelegramDirectory directory;
    private final NotificationHistory history;
    private final AuditPort audit;
    private volatile String cachedBotUsername;

    public TelegramLinkService(JdbcTemplate jdbc, TelegramSettings settings, TelegramClient client, TelegramAlertAdapter telegram,
                               TelegramDirectory directory, NotificationHistory history, AuditPort audit) {
        this.jdbc = jdbc; this.settings = settings; this.client = client; this.telegram = telegram;
        this.directory = directory; this.history = history; this.audit = audit;
    }

    /** Nombre del bot oficial (configurado o consultado una vez a Telegram). */
    public String botUsername() {
        if (!settings.botUsername().isEmpty()) return settings.botUsername();
        String cached = cachedBotUsername;
        if (cached != null || !settings.botConfigured()) return cached;
        try {
            String name = client.getBotUsername();
            if (!name.isBlank()) cachedBotUsername = name;
        } catch (TelegramClient.TelegramException error) {
            log.warn("No se pudo obtener el nombre del bot de Telegram: {}", error.getMessage());
        }
        return cachedBotUsername;
    }

    public Map<String, Object> status(String username) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("botAvailable", settings.botConfigured());
        out.put("botUsername", settings.botConfigured() ? botUsername() : null);
        out.put("linkingAvailable", settings.pollingEnabled());
        Optional<Map<String, Object>> link = jdbc.queryForList(
                "SELECT chat_id, telegram_usuario, alertas_personales, alertas_bases, vinculado FROM sistema.telegram_vinculos WHERE usuario=?", username)
                .stream().findFirst();
        out.put("linked", link.isPresent());
        link.ifPresent(l -> {
            out.put("chat", TelegramDirectory.mask((String) l.get("chat_id")));
            out.put("telegramUser", l.get("telegram_usuario"));
            out.put("personalAlerts", l.get("alertas_personales"));
            out.put("databaseAlerts", l.get("alertas_bases"));
            Object at = l.get("vinculado");
            out.put("linkedAt", at instanceof java.sql.Timestamp ts ? ts.toInstant().toString() : String.valueOf(at));
        });
        out.put("databases", directory.databasesOf(username));
        return out;
    }

    /** Genera un código nuevo; invalida los códigos anteriores sin usar del mismo usuario. */
    public Code createCode(String username) {
        if (!settings.botConfigured()) throw new IllegalStateException("El bot oficial de DB-Shield aún no está configurado. Contacta al administrador.");
        if (!settings.pollingEnabled()) throw new IllegalStateException("La vinculación está desactivada en el servidor (DBSHIELD_TELEGRAM_COMMANDS_ENABLED=false).");
        String bot = botUsername();
        if (bot == null || bot.isBlank()) throw new IllegalStateException("No se pudo obtener el nombre del bot. Configura TELEGRAM_BOT_USERNAME o revisa TELEGRAM_BOT_TOKEN.");
        byte[] raw = new byte[24];
        RANDOM.nextBytes(raw);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(raw); // 32 caracteres, 192 bits
        Instant expires = Instant.now().plus(CODE_TTL);
        jdbc.update("DELETE FROM sistema.telegram_codigos WHERE usuario=? AND usado IS NULL", username);
        jdbc.update("INSERT INTO sistema.telegram_codigos(codigo_hash, usuario, expira) VALUES (?,?,?)",
                hash(code), username, java.sql.Timestamp.from(expires));
        return new Code(code, expires, "https://t.me/" + bot + "?start=" + code, bot);
    }

    /**
     * Consume un código recibido por el bot. Un solo uso: la marca "usado" se aplica con una
     * actualización condicional, por lo que dos mensajes simultáneos no pueden reutilizarlo.
     */
    public Outcome consume(String code, String chatId, String telegramUser, String chatType) {
        if (code == null || !CODE_FORMAT.matcher(code).matches()) return new Outcome(LinkResult.INVALID_CODE, null);
        if (!"private".equals(chatType)) return new Outcome(LinkResult.NOT_PRIVATE, null);
        if (chatId == null || !chatId.matches("^-?[0-9]{1,20}$")) return new Outcome(LinkResult.INVALID_CODE, null);
        String codeHash = hash(code);
        List<String> owner = jdbc.queryForList(
                "SELECT usuario FROM sistema.telegram_codigos WHERE codigo_hash=? AND usado IS NULL AND expira > CURRENT_TIMESTAMP", String.class, codeHash);
        if (owner.isEmpty()) return new Outcome(LinkResult.INVALID_CODE, null);
        int claimed = jdbc.update("UPDATE sistema.telegram_codigos SET usado=CURRENT_TIMESTAMP WHERE codigo_hash=? AND usado IS NULL AND expira > CURRENT_TIMESTAMP", codeHash);
        if (claimed != 1) return new Outcome(LinkResult.INVALID_CODE, null);
        String username = owner.get(0);
        List<String> current = jdbc.queryForList("SELECT usuario FROM sistema.telegram_vinculos WHERE chat_id=?", String.class, chatId);
        if (!current.isEmpty() && !current.get(0).equals(username)) return new Outcome(LinkResult.CHAT_IN_USE, username);
        String tgUser = telegramUser == null || telegramUser.isBlank() ? null : NotificationHistory.truncate(telegramUser, 64);
        try {
            jdbc.update("""
                    INSERT INTO sistema.telegram_vinculos(usuario, chat_id, telegram_usuario) VALUES (?,?,?)
                    ON CONFLICT (usuario) DO UPDATE SET chat_id=EXCLUDED.chat_id, telegram_usuario=EXCLUDED.telegram_usuario, vinculado=CURRENT_TIMESTAMP""",
                    username, chatId, tgUser);
        } catch (DataIntegrityViolationException race) {
            return new Outcome(LinkResult.CHAT_IN_USE, username);
        }
        safeAudit(username, "TELEGRAM_VINCULADO", "Chat " + TelegramDirectory.mask(chatId));
        return new Outcome(LinkResult.LINKED, username);
    }

    @Override
    public String link(String code, String chatId, String telegramUser, String chatType) {
        Outcome outcome = consume(code, chatId, telegramUser, chatType);
        return switch (outcome.result()) {
            case LINKED -> "✅ <b>Cuenta vinculada</b>\nEste Telegram quedó vinculado a la cuenta <b>" + escape(outcome.username())
                    + "</b> de DB-Shield. Desde ahora recibirás aquí las alertas de tu cuenta y de tus bases de datos.\n\n"
                    + "Puedes desvincularlo cuando quieras en DB-Shield → Notificaciones → Telegram.";
            case CHAT_IN_USE -> "⚠️ Este Telegram ya está vinculado a otra cuenta de DB-Shield. Desvincúlalo primero desde esa cuenta.";
            case NOT_PRIVATE -> "⚠️ Por seguridad, la vinculación solo funciona en un chat privado con el bot.";
            case INVALID_CODE -> "⚠️ El enlace de vinculación no es válido, ya se usó o expiró (dura 10 minutos).\n"
                    + "Genera uno nuevo en DB-Shield → Notificaciones → Telegram → <b>Conectar mi Telegram</b>.";
        };
    }

    static String escape(String value) {
        return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    public boolean unlink(String username) {
        boolean removed = jdbc.update("DELETE FROM sistema.telegram_vinculos WHERE usuario=?", username) == 1;
        jdbc.update("DELETE FROM sistema.telegram_codigos WHERE usuario=? AND usado IS NULL", username);
        if (removed) safeAudit(username, "TELEGRAM_DESVINCULADO", "El usuario desvinculó su Telegram");
        return removed;
    }

    public void updatePreferences(String username, boolean personal, boolean databases) {
        if (jdbc.update("UPDATE sistema.telegram_vinculos SET alertas_personales=?, alertas_bases=? WHERE usuario=?", personal, databases, username) != 1)
            throw new IllegalStateException("Primero vincula tu cuenta de Telegram.");
    }

    /** Notificación de prueba al chat del propio usuario (síncrona, con el error real de Telegram). */
    public void sendTest(String username) throws TelegramClient.TelegramException {
        List<String> chat = jdbc.queryForList("SELECT chat_id FROM sistema.telegram_vinculos WHERE usuario=?", String.class, username);
        if (chat.isEmpty()) throw new IllegalStateException("Primero vincula tu cuenta de Telegram.");
        SecurityAlert alert = SecurityAlert.builder("TELEGRAM_TEST", SecurityAlert.Severity.INFO, "Notificación de prueba")
                .detail("Cuenta DB-Shield", username)
                .detail("Resultado", "Tu Telegram está vinculado y recibirá tus alertas.")
                .build();
        long id = history.recordDirect(UUID.randomUUID().toString(), "TELEGRAM_TEST", username);
        try {
            telegram.sendDirect(chat.get(0), TelegramMessageFormatter.format(alert, 0, settings.zone()));
            if (id >= 0) history.result(id, true, null);
        } catch (TelegramClient.TelegramException | IllegalStateException error) {
            if (id >= 0) history.result(id, false, error.getMessage());
            throw error;
        }
    }

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 300_000)
    public void purgeExpiredCodes() {
        try {
            jdbc.update("DELETE FROM sistema.telegram_codigos WHERE expira < CURRENT_TIMESTAMP - INTERVAL '1 day'");
        } catch (RuntimeException error) {
            log.debug("Limpieza de códigos de Telegram omitida: {}", error.getMessage());
        }
    }

    private void safeAudit(String user, String action, String detail) {
        try { audit.logAdminAction(user, action, detail); }
        catch (RuntimeException error) { log.warn("No se pudo auditar {}: {}", action, error.getMessage()); }
    }

    static String hash(String code) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
