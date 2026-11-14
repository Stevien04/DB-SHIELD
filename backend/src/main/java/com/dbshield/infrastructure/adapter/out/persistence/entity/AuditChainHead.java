package com.dbshield.infrastructure.adapter.out.persistence.entity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
@Entity @Table(name="audit_chain_head") @Getter @Setter
public class AuditChainHead {
    @Id private Integer id;
    @Column(name="last_id", nullable=false) private long lastId;
    @Column(name="last_hash", nullable=false, length=64) private String lastHash;
}
