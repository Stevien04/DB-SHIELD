package com.dbshield.infrastructure.observability;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.AppenderBase;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Appender de Logback que conserva en memoria los últimos eventos de log para
 * consultarlos desde el panel de Observabilidad sin acceso al servidor.
 * Los logs completos y rotados siguen en el archivo configurado en logback-spring.xml.
 */
public class InMemoryLogAppender extends AppenderBase<ILoggingEvent> {
    public static final int CAPACITY = 1000;
    private static final int MAX_MESSAGE = 2000;
    private static final Deque<LogEntry> BUFFER = new ArrayDeque<>(CAPACITY);
    private static final Map<String, AtomicLong> COUNTS = new LinkedHashMap<>();
    private static final AtomicLong SEQUENCE = new AtomicLong();

    static {
        for (String level : List.of("ERROR", "WARN", "INFO", "DEBUG", "TRACE")) COUNTS.put(level, new AtomicLong());
    }

    public record LogEntry(long seq, String timestamp, String level, String logger, String thread,
                           String requestId, String user, String message, String exception) { }

    @Override
    protected void append(ILoggingEvent event) {
        Map<String, String> mdc = event.getMDCPropertyMap();
        String message = event.getFormattedMessage();
        if (message != null && message.length() > MAX_MESSAGE) message = message.substring(0, MAX_MESSAGE) + "…";
        IThrowableProxy error = event.getThrowableProxy();
        String exception = error == null ? null : error.getClassName() + ": " + error.getMessage();
        String logger = event.getLoggerName();
        LogEntry entry = new LogEntry(SEQUENCE.incrementAndGet(), Instant.ofEpochMilli(event.getTimeStamp()).toString(),
                event.getLevel().toString(), logger, event.getThreadName(),
                mdc == null ? null : mdc.get("requestId"), mdc == null ? null : mdc.get("user"), message, exception);
        synchronized (BUFFER) {
            if (BUFFER.size() >= CAPACITY) BUFFER.removeFirst();
            BUFFER.addLast(entry);
        }
        AtomicLong counter = COUNTS.get(entry.level());
        if (counter != null) counter.incrementAndGet();
    }

    /** Eventos más recientes primero, filtrados por nivel mínimo y texto. */
    public static List<LogEntry> recent(String minLevel, String text, int limit) {
        int threshold = rank(minLevel);
        String needle = text == null || text.isBlank() ? null : text.toLowerCase();
        List<LogEntry> result = new ArrayList<>();
        synchronized (BUFFER) {
            var iterator = BUFFER.descendingIterator();
            while (iterator.hasNext() && result.size() < limit) {
                LogEntry e = iterator.next();
                if (rank(e.level()) > threshold) continue;
                if (needle != null && !matches(e, needle)) continue;
                result.add(e);
            }
        }
        return result;
    }

    public static Map<String, Long> countsByLevel() {
        Map<String, Long> copy = new LinkedHashMap<>();
        COUNTS.forEach((k, v) -> copy.put(k, v.get()));
        return copy;
    }

    public static int buffered() {
        synchronized (BUFFER) { return BUFFER.size(); }
    }

    private static boolean matches(LogEntry e, String needle) {
        for (String field : new String[]{e.message(), e.logger(), e.requestId(), e.user(), e.exception()}) {
            if (field != null && field.toLowerCase().contains(needle)) return true;
        }
        return false;
    }

    /** ERROR=0 … TRACE=4; un nivel desconocido equivale a TRACE (muestra todo). */
    static int rank(String level) {
        if (level == null) return 4;
        return switch (level.toUpperCase()) {
            case "ERROR" -> 0;
            case "WARN" -> 1;
            case "INFO" -> 2;
            case "DEBUG" -> 3;
            default -> 4;
        };
    }
}
