package com.dbshield.infrastructure.adapter.out.telegram;

import com.dbshield.domain.model.SecurityAlert;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/** Convierte una alerta en un mensaje HTML de Telegram, escapando todo texto variable. */
public final class TelegramMessageFormatter {
    static final int MAX_VALUE_LENGTH = 300;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");

    private TelegramMessageFormatter() {}

    public static String format(SecurityAlert alert, int suppressedBefore, ZoneId zone) {
        StringBuilder text = new StringBuilder();
        text.append(icon(alert.severity())).append(" <b>DB-Shield · ").append(escape(alert.title())).append("</b>\n");
        text.append("Gravedad: <b>").append(label(alert.severity())).append("</b>\n\n");
        for (Map.Entry<String, String> detail : alert.details().entrySet()) {
            text.append("<b>").append(escape(detail.getKey())).append(":</b> ")
                .append(escape(shorten(detail.getValue()))).append('\n');
        }
        text.append("\n🕒 ").append(time(alert.occurredAt(), zone));
        if (suppressedBefore > 0) {
            text.append("\n<i>+").append(suppressedBefore)
                .append(suppressedBefore == 1 ? " evento similar agrupado" : " eventos similares agrupados")
                .append(" desde la alerta anterior</i>");
        }
        return text.toString();
    }

    public static String time(Instant instant, ZoneId zone) {
        return DATE.format(instant.atZone(zone)) + " (" + zoneLabel(zone) + ")";
    }

    /** Tacna comparte la zona horaria de Lima (UTC-5); se muestra la ciudad del proyecto. */
    static String zoneLabel(ZoneId zone) {
        return "America/Lima".equals(zone.getId()) ? "Tacna, Perú" : zone.getId();
    }

    public static String escape(String value) {
        if (value == null) return "";
        StringBuilder out = new StringBuilder(value.length());
        for (char c : value.toCharArray()) {
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                default -> out.append(Character.isISOControl(c) && c != '\n' ? ' ' : c);
            }
        }
        return out.toString();
    }

    private static String shorten(String value) {
        return value.length() <= MAX_VALUE_LENGTH ? value : value.substring(0, MAX_VALUE_LENGTH) + "…";
    }

    private static String icon(SecurityAlert.Severity severity) {
        return switch (severity) {
            case CRITICAL -> "🚨";
            case WARNING -> "⚠️";
            case INFO -> "ℹ️";
        };
    }

    private static String label(SecurityAlert.Severity severity) {
        return switch (severity) {
            case CRITICAL -> "CRÍTICA";
            case WARNING -> "ADVERTENCIA";
            case INFO -> "INFORMATIVA";
        };
    }
}
