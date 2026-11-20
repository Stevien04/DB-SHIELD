package com.dbshield.infrastructure.adapter.out.persistence.entity;
import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
@Entity @Table(name="proxy_history_events",indexes={@Index(name="idx_proxy_history_time",columnList="timestamp"),
    @Index(name="idx_proxy_history_connection",columnList="connection_id,timestamp")})
@Getter @Setter
public class ProxyHistoryEvent {
    @Id @Column(length=36) private String id;
    private Instant timestamp;
    @Column(name="connection_id") private Long connectionId;
    @Column(name="database_name") private String databaseName;
    @Column(name="database_user") private String databaseUser;
    private String origin;
    private String decision;
    private String rule;
}
