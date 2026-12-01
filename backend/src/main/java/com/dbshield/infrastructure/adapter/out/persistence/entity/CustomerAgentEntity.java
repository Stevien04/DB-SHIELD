package com.dbshield.infrastructure.adapter.out.persistence.entity;

import jakarta.persistence.*;
import java.time.Instant;
import lombok.Data;

/** Agente DB-Shield instalado en la nube del cliente (paso 10). */
@Data @Entity @Table(name = "agentes_cliente", schema = "sistema")
public class CustomerAgentEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "propietario", nullable = false) private String owner;
    @Column(name = "nombre", nullable = false, length = 100) private String name;
    /** SHA-256 de la clave; la clave solo se muestra al crearla. */
    @Column(name = "huella", nullable = false, unique = true, length = 64) private String fingerprint;
    @Column(name = "prefijo", nullable = false, length = 16) private String prefix;
    @Column(name = "activo", nullable = false) private boolean active = true;
    @Column(name = "creado", nullable = false) private Instant createdAt = Instant.now();
    @Column(name = "ultimo_latido") private Instant lastHeartbeat;
    @Column(name = "version", length = 32) private String version;
    /** Último estado informado (rutas activas, eventos pendientes), JSON. */
    @Column(name = "estado", columnDefinition = "TEXT") private String status;
    @Column(name = "alerta_caida", nullable = false) private boolean offlineAlerted;
    /** AGENTE (red), POSTGRES_EXT (extensión) o MYSQL_PLUGIN (plugin): dónde corre DB-Shield. */
    @Column(name = "tipo", nullable = false, length = 20) private String kind = KIND_AGENT;

    public static final String KIND_AGENT = "AGENTE";
    public static final String KIND_POSTGRES = "POSTGRES_EXT";
    public static final String KIND_MYSQL = "MYSQL_PLUGIN";

    public boolean inEngine() {
        return !KIND_AGENT.equals(kind);
    }
}
