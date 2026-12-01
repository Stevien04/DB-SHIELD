package com.dbshield.infrastructure.adapter.out.persistence;

import com.dbshield.infrastructure.adapter.out.persistence.entity.CustomerAgentEntity;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CustomerAgentRepository extends JpaRepository<CustomerAgentEntity, Long> {
    Optional<CustomerAgentEntity> findByFingerprintAndActiveTrue(String fingerprint);
    List<CustomerAgentEntity> findByOwnerOrderByIdDesc(String owner);
    List<CustomerAgentEntity> findByActiveTrueAndLastHeartbeatNotNull();
}
