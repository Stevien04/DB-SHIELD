package com.dbshield.infrastructure.adapter.out.audit;

import com.dbshield.application.port.out.AuditPort;
import com.dbshield.infrastructure.adapter.out.persistence.*;
import com.dbshield.infrastructure.adapter.out.persistence.entity.AuditLogEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.Map;

@Slf4j @Component @Primary @RequiredArgsConstructor
public class ImmutableAuditAdapter implements AuditPort {
    private final AuditLogRepository repository;
    private final AuditChainHeadRepository heads;
    private final ObjectMapper json;

    /** A committed intent survives a later business rollback; callers must not swallow failures. */
    @Override @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void logAdminAction(String username, String action, String details) {
        try {
            var head = heads.lockHead().orElseThrow(() -> new IllegalStateException("Falta migración de auditoría"));
            var tail = repository.findTopByOrderByIdDesc();
            if (tail.map(e -> e.getId() != head.getLastId() || !e.getHash().equals(head.getLastHash()))
                    .orElse(head.getLastId() != 0)) throw new IllegalStateException("La cola de auditoría fue alterada");
            AuditLogEntity entry = new AuditLogEntity();
            entry.setTimestamp(LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS));
            entry.setUsername(username); entry.setAction(action); entry.setDetails(details);
            entry.setHashVersion(2); entry.setPreviousHash(head.getLastHash());
            entry.setHash(AuditHashes.hash(entry, json));
            repository.saveAndFlush(entry);
            head.setLastId(entry.getId()); head.setLastHash(entry.getHash());
            heads.saveAndFlush(head);
            log.info("AUDIT {}", json.writeValueAsString(Map.of("id",entry.getId(),"timestamp",entry.getTimestamp().toString(),
                "user",username,"action",action,"hash",entry.getHash())));
        } catch (Exception error) {
            log.error("No se pudo confirmar la auditoría", error);
            throw new AuditUnavailableException(error);
        }
    }
}
