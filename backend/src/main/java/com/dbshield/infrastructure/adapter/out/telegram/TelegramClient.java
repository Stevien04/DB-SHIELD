package com.dbshield.infrastructure.adapter.out.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Cliente mínimo de la Bot API de Telegram (https://core.telegram.org/bots/api).
 * Solo usa dos métodos: sendMessage (enviar alertas) y getUpdates (recibir comandos).
 * El token nunca se escribe en logs ni en mensajes de error.
 */
@Component
public class TelegramClient {
    static final int MAX_ATTEMPTS = 3;
    private static final long MAX_RETRY_AFTER_SECONDS = 30;

    private final TelegramSettings settings;
    private final ObjectMapper json;
    private final HttpClient http;
    private final Sleeper sleeper;

    @org.springframework.beans.factory.annotation.Autowired
    public TelegramClient(TelegramSettings settings, ObjectMapper json) {
        this(settings, json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(), Thread::sleep);
    }

    TelegramClient(TelegramSettings settings, ObjectMapper json, HttpClient http, Sleeper sleeper) {
        this.settings = settings;
        this.json = json;
        this.http = http;
        this.sleeper = sleeper;
    }

    /** Envía un mensaje HTML. Reintenta ante límites de Telegram (429) o fallos temporales (5xx/red). */
    public void sendMessage(String chatId, String html) throws TelegramException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("chat_id", chatId);
        body.put("text", html);
        body.put("parse_mode", "HTML");
        body.put("disable_web_page_preview", true);

        TelegramException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                JsonNode response = call("sendMessage", body, Duration.ofSeconds(10));
                if (response.path("ok").asBoolean(false)) return;
                last = new TelegramException(describe(response), response.path("error_code").asInt(0));
                int code = last.errorCode();
                if (code != 429 && code < 500) throw last; // 400/401/403: token o chat incorrectos; reintentar no ayuda
                if (attempt == MAX_ATTEMPTS) break;
                if (code == 429) {
                    long wait = Math.min(MAX_RETRY_AFTER_SECONDS,
                            Math.max(1, response.path("parameters").path("retry_after").asLong(1)));
                    pause(wait * 1000);
                } else {
                    pause(attempt * 1000L);
                }
            } catch (IOException networkError) {
                last = new TelegramException("Sin conexión con Telegram: " + sanitize(networkError.getMessage()), 0);
                if (attempt < MAX_ATTEMPTS) pause(attempt * 1000L);
            }
        }
        throw last;
    }

    /** Lectura de comandos por long polling. Devuelve el arreglo "result" de la API. */
    public JsonNode getUpdates(long offset, int timeoutSeconds) throws TelegramException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("offset", offset);
        body.put("timeout", timeoutSeconds);
        body.put("allowed_updates", new String[]{"message"});
        try {
            JsonNode response = call("getUpdates", body, Duration.ofSeconds(timeoutSeconds + 10L));
            if (!response.path("ok").asBoolean(false))
                throw new TelegramException(describe(response), response.path("error_code").asInt(0));
            return response.path("result");
        } catch (IOException networkError) {
            throw new TelegramException("Sin conexión con Telegram: " + sanitize(networkError.getMessage()), 0);
        }
    }

    /** Nombre público del bot (sin @), para construir el enlace t.me/&lt;bot&gt;. */
    public String getBotUsername() throws TelegramException {
        try {
            JsonNode response = call("getMe", Map.of(), Duration.ofSeconds(10));
            if (!response.path("ok").asBoolean(false))
                throw new TelegramException(describe(response), response.path("error_code").asInt(0));
            return response.path("result").path("username").asText("");
        } catch (IOException networkError) {
            throw new TelegramException("Sin conexión con Telegram: " + sanitize(networkError.getMessage()), 0);
        }
    }

    private JsonNode call(String method, Map<String, Object> body, Duration timeout) throws IOException, TelegramException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(settings.apiBaseUrl() + "/bot" + settings.botToken() + "/" + method))
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String text = response.body();
            if (text == null || text.isBlank())
                throw new TelegramException("Respuesta vacía de Telegram (HTTP " + response.statusCode() + ")", response.statusCode());
            try {
                return json.readTree(text);
            } catch (IOException notJson) {
                throw new TelegramException("Respuesta no válida de Telegram (HTTP " + response.statusCode() + ")", response.statusCode());
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new TelegramException("Envío interrumpido", 0);
        }
    }

    private void pause(long millis) throws TelegramException {
        try {
            sleeper.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new TelegramException("Envío interrumpido", 0);
        }
    }

    private static String describe(JsonNode response) {
        String description = response.path("description").asText("");
        int code = response.path("error_code").asInt(0);
        String hint = switch (code) {
            case 401 -> " (revisa TELEGRAM_BOT_TOKEN)";
            case 400 -> description.toLowerCase().contains("chat not found") ? " (revisa TELEGRAM_CHAT_ID y escribe /start al bot)" : "";
            case 403 -> " (el bot fue bloqueado o no pertenece al chat)";
            default -> "";
        };
        return "Telegram respondió " + code + ": " + (description.isBlank() ? "error desconocido" : description) + hint;
    }

    private String sanitize(String message) {
        if (message == null) return "error de red";
        String token = settings.botToken();
        return token.isEmpty() ? message : message.replace(token, "***");
    }

    @FunctionalInterface
    interface Sleeper { void sleep(long millis) throws InterruptedException; }

    public static class TelegramException extends Exception {
        private final int errorCode;
        public TelegramException(String message, int errorCode) { super(message); this.errorCode = errorCode; }
        public int errorCode() { return errorCode; }
    }
}
