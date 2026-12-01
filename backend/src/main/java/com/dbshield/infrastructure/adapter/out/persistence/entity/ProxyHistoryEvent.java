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
    /** Motor protegido (postgresql, mysql, mariadb). Nulo en eventos del proxy Python. */
    @Column(length=32) private String engine;
    /** Usuario final declarado por la aplicación (SET dbshield.usuario_app o SDK). */
    @Column(name="app_user",length=256) private String appUser;
    /** IP real del visitante declarada por la aplicación. */
    @Column(name="client_ip",length=64) private String clientIp;
    /** Ruta o página de la aplicación declarada por el SDK. */
    @Column(name="app_route",length=256) private String appRoute;
    /** Monitoreo de salida (extensión dbshield): SELECT, INSERT, UPDATE, DELETE, MERGE. */
    @Column(length=16) private String operation;
    /** Tablas tocadas, separadas por comas (esquema.tabla). */
    @Column(name="table_names",length=512) private String tableNames;
    @Column(name="row_count") private Long rowCount;
    @Column(name="duration_ms") private Double durationMs;
    /** Origen del evento: nulo (agente o extensión) o "provider-log" (logs del proveedor). */
    @Column(length=32) private String source;
}
