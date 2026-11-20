package com.dbshield.infrastructure.observability;
import com.dbshield.application.port.out.SecurityAlertPort;
import com.dbshield.infrastructure.adapter.out.persistence.DatabaseConnectionRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.DatabaseConnectionEntity;
import com.dbshield.infrastructure.adapter.out.persistence.entity.ProxyHistoryEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.nio.file.*;
@Slf4j @Component @RequiredArgsConstructor
public class ProxyHistoryImporter {
    private final ProxyHistoryWriter writer;
    private final ObjectMapper json;
    private final SecurityAlertPort alerts;
    private final DatabaseConnectionRepository connections;
    @Value("${DBSHIELD_PROXY_EVENTS_DIR:}") private String directory;
    @Scheduled(fixedDelay=2000) public synchronized void importPending() {
        if(directory.isBlank()) return;
        Path queue=Path.of(directory,"pending-history");
        if(!Files.isDirectory(queue)) return;
        try(var files=Files.list(queue)) {
            for(Path file:files.filter(p -> p.getFileName().toString().endsWith(".json")).limit(500).toList()) {
                // Transaction commits before acknowledgement. Retrying a duplicate ID is harmless.
                ProxyHistoryEvent saved=writer.persist(json.readTree(Files.readString(file)));
                Files.delete(file);
                // Solo se alerta tras confirmar la transacción y una sola vez por evento.
                if(saved!=null && "blocked".equals(saved.getDecision())) alertBlocked(saved);
            }
        } catch(Exception error) { log.error("No se pudo importar historial; se conserva la cola para reintentar",error); }
    }
    private void alertBlocked(ProxyHistoryEvent event) {
        try {
            String name=event.getConnectionId()==null?null:connections.findById(event.getConnectionId())
                .map(DatabaseConnectionEntity::getName).orElse(null);
            alerts.notify(SecurityAlertFactory.proxyBlocked(event,name));
        } catch(RuntimeException error) { log.warn("No se pudo generar la alerta del bloqueo {}",event.getId(),error); }
    }
}
