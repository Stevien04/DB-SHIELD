package com.dbshield.infrastructure.adapter.out.telegram;

import com.dbshield.application.port.out.SecurityAlertPort;
import com.dbshield.domain.model.SecurityAlert;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Adaptador de salida que envía las alertas de seguridad a un chat de Telegram.
 *
 * <ul>
 *   <li>Asíncrono: el login o el proxy nunca esperan a Telegram.</li>
 *   <li>Anti-spam: alertas con la misma clave se agrupan durante el periodo de enfriamiento.</li>
 *   <li>Cola acotada: si Telegram no responde, se descartan alertas en lugar de agotar memoria.</li>
 *   <li>Telemetría: contador dbshield.telegram.alerts{result=...} visible en Prometheus/Grafana.</li>
 * </ul>
 */
@Slf4j
@Component
public class TelegramAlertAdapter implements SecurityAlertPort, DisposableBean {
    static final int QUEUE_CAPACITY = 200;
    private static final int MAX_TRACKED_KEYS = 1000;

    private final TelegramSettings settings;
    private final TelegramClient client;
    private final Clock clock;
    private final ThreadPoolExecutor executor;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final MeterRegistry metrics;

    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicLong grouped = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private volatile Instant lastSuccessAt;
    private volatile Instant lastErrorAt;
    private volatile String lastError;

    @org.springframework.beans.factory.annotation.Autowired
    public TelegramAlertAdapter(TelegramSettings settings, TelegramClient client, MeterRegistry metrics) {
        this(settings, client, metrics, Clock.systemUTC());
    }

    TelegramAlertAdapter(TelegramSettings settings, TelegramClient client, MeterRegistry metrics, Clock clock) {
        this.settings = settings;
        this.client = client;
        this.metrics = metrics;
        this.clock = clock;
        this.executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY), runnable -> {
                    Thread thread = new Thread(runnable, "telegram-alerts");
                    thread.setDaemon(true);
                    return thread;
                });
        for (String result : new String[]{"sent", "failed", "grouped", "dropped", "disabled"}) counter(result);
        if (settings.isEnabled()) log.info("Integración Telegram activa (chat {})", settings.maskedChatId());
        else log.info("Integración Telegram inactiva: {}", settings.disabledReason());
    }

    @Override
    public void notify(SecurityAlert alert) {
        if (alert == null) return;
        if (!settings.isEnabled()) { counter("disabled").increment(); return; }
        Integer groupedBefore = admit(alert);
        if (groupedBefore == null) {
            grouped.incrementAndGet();
            counter("grouped").increment();
            return;
        }
        try {
            executor.execute(() -> deliver(alert, groupedBefore));
        } catch (RejectedExecutionException full) {
            dropped.incrementAndGet();
            counter("dropped").increment();
            log.warn("Cola de alertas Telegram llena; se descarta alerta {}", alert.type());
        }
    }

    /** Envío inmediato para el botón "Enviar prueba" del panel. Lanza el error real de Telegram. */
    public void sendTest(String requestedBy) throws TelegramClient.TelegramException {
        requireEnabled();
        SecurityAlert alert = SecurityAlert.builder("TELEGRAM_TEST", SecurityAlert.Severity.INFO, "Prueba de integración")
                .detail("Solicitado por", requestedBy)
                .detail("Resultado", "Si lees este mensaje, DB-Shield puede enviarte alertas.")
                .occurredAt(clock.instant())
                .build();
        sendNow(settings.chatId(), TelegramMessageFormatter.format(alert, 0, settings.zone()));
    }

    /** Usado por el listener de comandos para responder en el mismo chat autorizado. */
    void reply(String html) {
        try {
            sendNow(settings.chatId(), html);
        } catch (TelegramClient.TelegramException error) {
            log.warn("No se pudo responder un comando de Telegram: {}", error.getMessage());
        }
    }

    public Map<String, Object> status() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("enabled", settings.isEnabled());
        status.put("reason", settings.disabledReason());
        status.put("chat", settings.maskedChatId());
        status.put("commandsEnabled", settings.commandsEnabled());
        status.put("cooldownSeconds", settings.cooldown().toSeconds());
        status.put("sent", sent.get());
        status.put("failed", failed.get());
        status.put("grouped", grouped.get());
        status.put("dropped", dropped.get());
        status.put("pending", executor.getQueue().size());
        status.put("lastSuccessAt", lastSuccessAt == null ? null : lastSuccessAt.toString());
        status.put("lastErrorAt", lastErrorAt == null ? null : lastErrorAt.toString());
        status.put("lastError", lastError);
        return status;
    }

    long sentCount() { return sent.get(); }

    private void deliver(SecurityAlert alert, int groupedBefore) {
        try {
            sendNow(settings.chatId(), TelegramMessageFormatter.format(alert, groupedBefore, settings.zone()));
        } catch (TelegramClient.TelegramException error) {
            log.warn("No se pudo enviar la alerta {} a Telegram: {}", alert.type(), error.getMessage());
        } catch (RuntimeException unexpected) {
            recordFailure(unexpected.getMessage());
            log.error("Error inesperado enviando alerta a Telegram", unexpected);
        }
    }

    private void sendNow(String chatId, String html) throws TelegramClient.TelegramException {
        try {
            client.sendMessage(chatId, html);
            sent.incrementAndGet();
            counter("sent").increment();
            lastSuccessAt = clock.instant();
        } catch (TelegramClient.TelegramException error) {
            recordFailure(error.getMessage());
            throw error;
        }
    }

    private void recordFailure(String message) {
        failed.incrementAndGet();
        counter("failed").increment();
        lastErrorAt = clock.instant();
        lastError = message;
    }

    private void requireEnabled() {
        if (!settings.isEnabled()) throw new IllegalStateException("Telegram no está configurado: " + settings.disabledReason());
    }

    /**
     * Devuelve cuántas alertas iguales se agruparon desde el último envío, o null si
     * esta alerta debe agruparse (todavía dentro del periodo de enfriamiento).
     */
    private Integer admit(SecurityAlert alert) {
        Instant now = clock.instant();
        if (windows.size() > MAX_TRACKED_KEYS) {
            Instant limit = now.minus(settings.cooldown());
            windows.entrySet().removeIf(entry -> entry.getValue().sentAt.isBefore(limit));
        }
        Integer[] result = new Integer[1];
        windows.compute(alert.dedupKey(), (key, window) -> {
            if (window != null && now.isBefore(window.sentAt.plus(settings.cooldown()))) {
                window.grouped++;
                result[0] = null;
                return window;
            }
            result[0] = window == null ? 0 : window.grouped;
            return new Window(now);
        });
        return result[0];
    }

    private Counter counter(String result) {
        return counters.computeIfAbsent(result, value -> Counter.builder("dbshield.telegram.alerts")
                .description("Alertas de seguridad enviadas a Telegram por resultado")
                .tag("result", value).register(metrics));
    }

    @Override
    public void destroy() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException interrupted) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private static final class Window {
        final Instant sentAt;
        int grouped;
        Window(Instant sentAt) { this.sentAt = sentAt; }
    }
}
