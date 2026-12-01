package com.dbshield.infrastructure.observability;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

/**
 * Importa los eventos del agente en cuanto aparecen, sin consultar cada 2 segundos.
 *
 * <p>Funciona como una alarma: el hilo queda dormido en el {@link WatchService} del sistema
 * operativo (inotify en Linux) y solo despierta cuando el agente deja un archivo nuevo en
 * {@code pending-history/}. Mientras no hay actividad, no consume nada.</p>
 */
@Slf4j @Component @RequiredArgsConstructor
public class ProxyEventWatcher {
    private final ProxyHistoryImporter importer;
    @Value("${DBSHIELD_PROXY_EVENTS_DIR:}") private String directory;
    private volatile Thread thread;

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (directory == null || directory.isBlank()) return;
        thread = Thread.ofPlatform().daemon().name("dbshield-proxy-watcher").start(this::run);
    }

    @PreDestroy
    public void stop() {
        Thread current = thread;
        if (current != null) current.interrupt();
    }

    private void run() {
        Path queue = Path.of(directory, "pending-history");
        while (!Thread.currentThread().isInterrupted()) {
            try (WatchService watcher = FileSystems.getDefault().newWatchService()) {
                Files.createDirectories(queue);
                // El agente escribe .tmp y lo renombra a .json: en Linux el renombrado llega como ENTRY_CREATE.
                queue.register(watcher, StandardWatchEventKinds.ENTRY_CREATE);
                importer.importPending(); // lo que llegó antes de empezar a vigilar
                log.info("Alertas por evento activas: vigilando {}", queue);
                while (!Thread.currentThread().isInterrupted()) {
                    WatchKey key = watcher.take();
                    boolean relevant = false;
                    for (WatchEvent<?> event : key.pollEvents()) {
                        if (event.kind() == StandardWatchEventKinds.OVERFLOW
                                || event.context().toString().endsWith(".json")) relevant = true;
                    }
                    if (relevant) importer.importPending();
                    if (!key.reset()) break; // la carpeta desapareció: se vuelve a registrar
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException error) {
                log.warn("No se pudo vigilar {}; se reintenta en 10 s", queue, error);
                try { TimeUnit.SECONDS.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        }
    }
}
