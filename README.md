# DB-Shield: Antivirus de Base de Datos

DB-Shield es un motor automatizado de escaneo y mitigación de amenazas en bases de datos con Arquitectura Hexagonal estricta.

## 🚀 Arranque Rápido (Docker)

El proyecto está diseñado para levantarse con un solo comando, con aislamiento de red total (frontend, backend, internal-db, y bds de prueba).

```bash
# Levantar el entorno completo (incluye las 2 bases de datos demo externas)
docker compose --profile demo up --build
```

**Usuarios por defecto (Demo):**
- **Administrador (DBA):** `admin` / `admin123` (Acceso total, depuración, restauración)
- **Usuario Regular:** (Debe ser creado por el DBA en el dashboard)

---

## 🏛️ Decisiones de Diseño

1. **Aislamiento en Docker**: El escáner (backend) corre en un entorno JRE mínimo. NUNCA lee binarios a disco, previendo ataques de malware en la propia herramienta.
2. **Bandera de Cuarentena (Convención)**: El aislamiento de amenazas usa *cuarentena lógica*. Las tablas del cliente deben contar con una columna booleana configurable (ej. `is_quarantined`). DB-Shield no guarda ni mueve filas a `internal-db` por cumplimiento normativo.
3. **Escáner BLOB en Memoria (Tika)**: Apache Tika procesa magic-bytes en fragmentos de memoria (InputStream) sin usar archivos temporales `File.createTempFile()`.
4. **Bitácora Inmutable (Chained Hashing)**: Inspirado en blockchain, cada acción en `audit_logs` encadena su SHA-256 con el hash anterior, garantizando resiliencia forense (RA-09, RA-07).
5. **Arquitectura Hexagonal**: La capa `domain` está sellada (garantizado vía `ArchUnit`). El Core no sabe qué es Spring, JPA o JDBC.

---

## 📍 Matriz de Trazabilidad (Requerimientos vs Código)

### Requerimientos Web (Frontend)
| Req | Descripción | Ubicación Frontend |
|---|---|---|
| **RW-01** | Login JWT y roles | `src/pages/Login.tsx`, `AuthContext.tsx` |
| **RW-02** | Gestión usuarios (DBA) | `src/pages/Dashboard.tsx` (En proceso) |
| **RW-03** | Dashboard de Salud | `src/pages/Dashboard.tsx` |
| **RW-04** | Consola de Escaneo | `src/pages/Scanner.tsx` (Fase 7 completada) |
| **RW-05** | Bóveda de Cuarentena | `src/pages/Quarantine.tsx` |
| **RW-06** | Restaurar / Depurar | `src/pages/Quarantine.tsx` (Botones DBA) |
| **RW-07** | Visor DAM en vivo | `src/pages/DamMonitor.tsx` |
| **RW-08** | Bitácora de acciones | `src/pages/AuditLog.tsx` |

### Requerimientos Backend (Motor)
| Req | Descripción | Ubicación Backend (Clase/Endpoint/Test) |
|---|---|---|
| **RA-01** | JDBC a Postgres/MySQL | `DynamicJdbcAdapter.java` |
| **RA-02** | Escáner BLOB en memoria | `TikaBlobScannerAdapter.java` |
| **RA-03** | Escáner metadatos (rápido)| `DynamicJdbcAdapter.extractTables/Columns` |
| **RA-04** | Auditoría AST (JSqlParser)| `JSqlParserAstAdapter.java` |
| **RA-05** | Cuarentena < 2 segundos | `DynamicJdbcAdapter.quarantineRecord` / `QuarantineTimeTest.java` |
| **RA-06** | Restauración lógica | `ThreatManageService.restoreThreat` |
| **RA-07** | DAM y catálogos en vivo | `DynamicDamAdapter.java` |
| **RA-08** | Filtrado por propietario | `ThreatManageService.listThreats` |
| **RA-09** | Depuración irreversible | `ThreatManageService.purgeThreat` (con pre-audit) |
| **RA-10** | Identidad internal-db | `JwtService.java`, `SecurityConfig.java` |

---

## 🧪 Pruebas
Ejecutar validaciones de arquitectura y tiempo de latencia:
```bash
cd backend
mvn test
```
*Garantiza que la capa de Dominio no importe bibliotecas de la Infraestructura y que el tiempo de cuarentena cumpla el SLA < 2s.*

<!-- START_AUTOMATED_DOCS -->
## 📚 Documentación Técnica Integral del Sistema (Generación Automatizada)

---

### 1. 📖 Diccionario de Datos de la Base de Datos

#### Tabla: `users`
Almacena las identidades, credenciales, roles y estados de suspensión de los usuarios del sistema.

| Columna | Tipo de Dato | Nulo | Clave | Valor Defecto | Descripción |
|---|---|:---:|:---:|---|---|
| `id` | `BIGINT` | NO | PK | Auto-incremental | Identificador único del usuario. |
| `username` | `VARCHAR(100)` | NO | UQ | - | Nombre de inicio de sesión único. |
| `password` | `VARCHAR(255)` | NO | - | - | Hash de contraseña cifrado con BCrypt. |
| `role` | `VARCHAR(50)` | NO | - | 'USER' | Rol en el sistema (`ADMIN_DBA`, `SECURITY_ANALYST`, `USER`). |
| `is_active` | `BOOLEAN` | NO | - | `TRUE` | Estado de habilitación de la cuenta. |
| `full_name` | `VARCHAR(255)` | SÍ | - | NULL | Nombre y apellidos del usuario. |
| `country` | `VARCHAR(255)` | SÍ | - | NULL | País de residencia registrado. |
| `city` | `VARCHAR(255)` | SÍ | - | NULL | Ciudad de origen. |
| `phone` | `VARCHAR(255)` | SÍ | - | NULL | Teléfono de contacto. |
| `google_subject`| `VARCHAR(255)` | SÍ | UQ | NULL | Identificador de federación OAuth2 Google. |
| `suspension_reason` | `VARCHAR(255)` | SÍ | - | NULL | Motivo de suspensión de la cuenta. |
| `suspended_at` | `TIMESTAMP` | SÍ | - | NULL | Fecha y hora en que se ejecutó la suspensión. |
| `created_at` | `TIMESTAMP` | NO | - | `CURRENT_TIMESTAMP` | Fecha de creación del registro. |

#### Tabla: `audit_logs` (Bitácora Inmutable)
Registro de auditoría forense con encadenamiento criptográfico recursivo SHA-256 (*chained hashing*).

| Columna | Tipo de Dato | Nulo | Clave | Valor Defecto | Descripción |
|---|---|:---:|:---:|---|---|
| `id` | `BIGINT` | NO | PK | Auto-incremental | Identificador secuencial de la transacción. |
| `timestamp` | `TIMESTAMP` | NO | - | `CURRENT_TIMESTAMP` | Marca temporal UTC inmutable del evento. |
| `username` | `VARCHAR(100)` | NO | - | - | Usuario o servicio autor de la acción. |
| `action` | `VARCHAR(100)` | NO | - | - | Acción realizada (`LOGIN`, `QUARANTINE_RECORD`, etc.). |
| `details` | `TEXT` | SÍ | - | NULL | Metadatos detallados de la operación ejecutada. |
| `previous_hash`| `VARCHAR(64)` | SÍ | - | - | Hash SHA-256 del registro inmediatamente anterior. |
| `current_hash` | `VARCHAR(64)` | NO | UQ | - | Hash SHA-256: `SHA256(prev_hash + timestamp + user + action + details)`. |

#### Tabla: `threats`
Registro histórico de amenazas detectadas, payloads maliciosos y tiempos de cuarentena (SLA).

| Columna | Tipo de Dato | Nulo | Clave | Valor Defecto | Descripción |
|---|---|:---:|:---:|---|---|
| `id` | `BIGINT` | NO | PK | Auto-incremental | Identificador del incidente de seguridad. |
| `target_database` | `VARCHAR(150)` | NO | - | - | Nombre de la base de datos origen de la amenaza. |
| `target_table` | `VARCHAR(150)` | NO | - | - | Tabla vulnerable donde reside el registro infectado. |
| `record_identifier` | `VARCHAR(255)` | NO | - | - | Llave primaria o identificador del registro comprometido. |
| `threat_type` | `VARCHAR(100)` | NO | - | - | Clasificación (`BLOB_MALWARE`, `SQL_INJECTION`, `AST_ANOMALY`). |
| `threat_signature` | `VARCHAR(255)` | SÍ | - | NULL | Hash de la firma de malware o patrón de ataque. |
| `payload_sample` | `TEXT` | SÍ | - | NULL | Muestra truncada o sanitizada de la carga maliciosa. |
| `detected_at` | `TIMESTAMP` | NO | - | `CURRENT_TIMESTAMP` | Momento exacto del descubrimiento de la amenaza. |
| `quarantined_at`| `TIMESTAMP` | SÍ | - | NULL | Momento en que se activó la bandera de aislamiento. |
| `quarantine_latency_ms` | `BIGINT` | SÍ | - | NULL | Latencia de cuarentena en milisegundos (SLA < 2000 ms). |
| `status` | `VARCHAR(50)` | NO | - | 'QUARANTINED' | Estado (`QUARANTINED`, `RESTORED`, `PURGED`). |

#### Tabla: `database_connections`
Catálogo de bases de datos remotas gestionadas y monitoreadas activamente por DB-Shield.

| Columna | Tipo de Dato | Nulo | Clave | Valor Defecto | Descripción |
|---|---|:---:|:---:|---|---|
| `id` | `BIGINT` | NO | PK | Auto-incremental | Identificador único de la conexión. |
| `name` | `VARCHAR(150)` | NO | - | - | Nombre comercial o descriptivo de la conexión. |
| `db_type` | `VARCHAR(50)` | NO | - | - | Motor RDBMS (`POSTGRESQL`, `MYSQL`, `ORACLE`). |
| `host` | `VARCHAR(255)` | NO | - | - | Dirección IP o dominio del servidor de base de datos. |
| `port` | `INT` | NO | - | - | Puerto TCP del motor relacional remoto. |
| `database_name`| `VARCHAR(150)` | NO | - | - | Nombre de la base de datos remota. |
| `username` | `VARCHAR(150)` | NO | - | - | Usuario de conexión con permisos de inspección. |
| `password` | `VARCHAR(255)` | NO | - | - | Credencial cifrada de acceso. |
| `is_active` | `BOOLEAN` | NO | - | `TRUE` | Estado de monitoreo de la conexión. |
| `use_ssl` | `BOOLEAN` | NO | - | `FALSE` | Habilitación de cifrado TLS/SSL en tránsito. |
| `ssl_ca_certificate` | `TEXT` | SÍ | - | NULL | Certificado CA raíz para validación de canal seguro. |
| `proxy_port` | `INT` | SÍ | - | NULL | Puerto asignado en el SQL Proxy para intercepción en vivo. |

#### Tabla: `api_keys`
Tokens de autenticación programática para integración con microservicios externos.

| Columna | Tipo de Dato | Nulo | Clave | Valor Defecto | Descripción |
|---|---|:---:|:---:|---|---|
| `id` | `BIGINT` | NO | PK | Auto-incremental | Identificador del token. |
| `key_name` | `VARCHAR(100)` | NO | - | - | Etiqueta del microservicio consumidor. |
| `api_key_hash` | `VARCHAR(64)` | NO | UQ | - | Hash SHA-256 de la API Key. |
| `assigned_user_id` | `BIGINT` | SÍ | FK | NULL | Referencia a `users.id` para trazabilidad. |
| `is_revoked` | `BOOLEAN` | NO | - | `FALSE` | Bandera de revocación de credenciales. |
| `expires_at` | `TIMESTAMP` | SÍ | - | NULL | Fecha límite de validez del token. |

---

### 2. 🗂️ Diagrama de Entidad-Relación (ERD)

```mermaid
erDiagram
    users ||--o{ audit_logs : "genera eventos"
    users ||--o{ api_keys : "posee llaves API"
    users ||--o{ threats : "administra / restaura"
    database_connections ||--o{ threats : "contiene incidentes"

    users {
        BIGINT id PK
        VARCHAR username UK
        VARCHAR password
        VARCHAR role
        BOOLEAN is_active
        VARCHAR full_name
        VARCHAR google_subject UK
        TIMESTAMP created_at
    }

    audit_logs {
        BIGINT id PK
        TIMESTAMP timestamp
        VARCHAR username
        VARCHAR action
        TEXT details
        VARCHAR previous_hash
        VARCHAR current_hash UK
    }

    threats {
        BIGINT id PK
        VARCHAR target_database
        VARCHAR target_table
        VARCHAR record_identifier
        VARCHAR threat_type
        VARCHAR threat_signature
        TEXT payload_sample
        TIMESTAMP detected_at
        BIGINT quarantine_latency_ms
        VARCHAR status
    }

    database_connections {
        BIGINT id PK
        VARCHAR name
        VARCHAR db_type
        VARCHAR host
        INT port
        VARCHAR database_name
        BOOLEAN is_active
        BOOLEAN use_ssl
        INT proxy_port
    }

    api_keys {
        BIGINT id PK
        VARCHAR key_name
        VARCHAR api_key_hash UK
        BIGINT assigned_user_id FK
        BOOLEAN is_revoked
        TIMESTAMP expires_at
    }
```

---

### 3. 🧩 Diagrama de Clases (Arquitectura Hexagonal)

```mermaid
classDiagram
    direction TB

    package "Domain Layer (Núcleo Puro)" {
        class User {
            +Long id
            +String username
            +String role
            +boolean isActive
            +hasPermission(String action) boolean
        }
        class Threat {
            +Long id
            +String targetDatabase
            +String targetTable
            +String recordIdentifier
            +ThreatType type
            +long quarantineLatencyMs
            +quarantine() void
            +restore() void
        }
        class DamEvent {
            +String query
            +String sourceIp
            +boolean isMalicious
            +long executionDurationMs
        }
        class AuditLog {
            +String previousHash
            +String currentHash
            +calculateHash() String
        }
    }

    package "Application Ports (Puertos)" {
        class ScannerPort {
            <<interface>>
            +scanBlob(byte[] data) ThreatReport
            +scanAst(String sql) AstAnalysis
        }
        class DatabaseAccessPort {
            <<interface>>
            +quarantineRecord(String db, String table, String id) boolean
            +restoreRecord(String db, String table, String id) boolean
        }
        class ThreatManageUseCase {
            <<interface>>
            +mitigateThreat(Threat threat) void
            +verifyIntegrityChain() boolean
        }
    }

    package "Infrastructure Adapters (Adaptadores)" {
        class TikaBlobScannerAdapter {
            +scanBlob(InputStream stream) ThreatReport
        }
        class JSqlParserAstAdapter {
            +scanAst(String sql) AstAnalysis
        }
        class DynamicJdbcAdapter {
            +quarantineRecord(String db, String table, String id) boolean
        }
        class ThreatManageService {
            -ScannerPort scanner
            -DatabaseAccessPort dbPort
            +mitigateThreat(Threat threat) void
        }
    }

    ThreatManageUseCase <|.. ThreatManageService
    ThreatManageService --> ScannerPort
    ThreatManageService --> DatabaseAccessPort
    ScannerPort <|.. TikaBlobScannerAdapter
    ScannerPort <|.. JSqlParserAstAdapter
    DatabaseAccessPort <|.. DynamicJdbcAdapter
    ThreatManageService --> Threat
    ThreatManageService --> AuditLog
```

---

### 4. 🏗️ Diagrama de Componentes del Sistema

```mermaid
flowchart TD
    subgraph Cliente["Navegadores & Clientes SQL"]
        UI["Frontend Web SPA (React + Tailwind)"]
        DBeaver["Clientes DB / DBeaver / Apps"]
    end

    subgraph Perímetro["Capa Perimetral & Balanceo"]
        Nginx["Servidor Nginx Reverse Proxy (SSL/TLS 443)"]
        SQLProxy["DB-Shield SQL Proxy Gateway (Python Asyncio :6543)"]
    end

    subgraph BackendCore["Motor Central DB-Shield (Spring Boot 3)"]
        API["REST Controllers & Auth JWT"]
        HexCore["Servicios de Dominio & Casos de Uso"]
        AST["Parser AST (JSqlParser)"]
        TIKA["Escáner BLOB en Memoria (Apache Tika)"]
        CHAIN["Módulo Bitácora Inmutable (SHA-256)"]
    end

    subgraph Persistencia["Capa de Datos"]
        InternalDB[("PostgreSQL Interno DB-Shield")]
        ClientDBs[("Bases de Datos Clientes (Postgres / MySQL)")]
        Backups[("Almacenamiento S3 Backups")]
    end

    UI -->|HTTPS / REST API| Nginx
    Nginx -->|Reverse Proxy| API
    DBeaver -->|Conexión SQL :6543| SQLProxy
    SQLProxy -->|Inspección y Enrutamiento| ClientDBs
    API --> HexCore
    HexCore --> AST
    HexCore --> TIKA
    HexCore --> CHAIN
    CHAIN --> InternalDB
    HexCore -->|JDBC Cuarentena < 2s| ClientDBs
    InternalDB -.->|Volcados Lógicos GZIP| Backups
```

---

### 5. 🚢 Diagrama de Despliegue de Infraestructura

```mermaid
flowchart TB
    subgraph Internet["Red Pública (Internet)"]
        UserBrowser["Navegador Web del Administrador DBA"]
        ExtApps["Aplicaciones y Clientes Externos"]
    end

    subgraph AWS_Cloud["Nube AWS / Infraestructura Terraform (us-east-1)"]
        subgraph PublicSubnet["Subred Pública (10.0.1.0/24)"]
            subgraph VPS["Instancia EC2 / VPS Ubuntu 22.04 LTS"]
                NginxDocker["Contenedor Docker: Nginx (Puertos 80, 443)"]
                FrontDocker["Contenedor Docker: Frontend SPA (React Vite)"]
                BackDocker["Contenedor Docker: Backend Spring Boot JRE 21 (:8080)"]
                ProxyDocker["Contenedor Docker: SQL Proxy Gateway (:6543)"]
            end
        end

        subgraph PrivateSubnet["Subred Privada de Bases de Datos (10.0.10.0/24)"]
            RDSPostgres[("Instancia Gestionada RDS PostgreSQL (:5432)")]
        end

        subgraph ObjectStorage["Almacenamiento Seguro S3"]
            S3Backup["Bucket S3: Versionado + Cifrado AES-256 (Backups)"]
        end
    end

    UserBrowser -->|HTTPS 443| NginxDocker
    ExtApps -->|SQL Wire :6543| ProxyDocker
    NginxDocker --> FrontDocker
    NginxDocker --> BackDocker
    ProxyDocker --> BackDocker
    BackDocker -->|JDBC Privado 5432| RDSPostgres
    BackDocker -.->|Copia Programada GZIP SHA256| S3Backup
```
<!-- END_AUTOMATED_DOCS -->
