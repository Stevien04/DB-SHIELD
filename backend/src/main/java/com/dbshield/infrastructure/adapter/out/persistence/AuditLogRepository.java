package com.dbshield.infrastructure.adapter.out.persistence;
import com.dbshield.infrastructure.adapter.out.persistence.entity.AuditLogEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDateTime;
import java.util.Optional;
public interface AuditLogRepository extends JpaRepository<AuditLogEntity, Long>, org.springframework.data.jpa.repository.JpaSpecificationExecutor<AuditLogEntity> {
    Optional<AuditLogEntity> findTopByOrderByIdDesc();
    long countByAction(String action);
    long countByActionAndTimestampAfter(String action, LocalDateTime after);
    java.util.List<AuditLogEntity> findTop50ByUsernameAndActionInOrderByIdDesc(String username, java.util.Collection<String> actions);
}
