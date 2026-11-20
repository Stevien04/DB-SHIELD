package com.dbshield.infrastructure.adapter.out.persistence;
import com.dbshield.infrastructure.adapter.out.persistence.entity.AuditChainHead;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import java.util.Optional;
public interface AuditChainHeadRepository extends JpaRepository<AuditChainHead,Integer> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from AuditChainHead h where h.id = 1")
    Optional<AuditChainHead> lockHead();
}
