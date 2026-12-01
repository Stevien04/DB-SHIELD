package com.dbshield.domain.model;
import lombok.Builder;
import lombok.Data;
import java.time.LocalDateTime;
@Data @Builder
public class Threat {
    private Long id;
    private Long clientDatabaseId;
    private String tableName;
    private String columnName;
    private String recordPk;
    private String threatType; // BLOB_MALWARE, SQL_INJECTION_AST
    private String fileHash; // SHA-256
    private boolean isQuarantined;
    private LocalDateTime detectedAt;
    /** FLAG (columna de cuarentena configurada) o EXTENSION (fila retenida por dbshield). */
    private String source;
    /** Clave original de la fila retenida por la extensión (recordPk es "q:<id>"). */
    private String originalPk;
    private String appUser;
    private String databaseUser;
}
