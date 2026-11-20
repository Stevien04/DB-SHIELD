# DB-SHIELD — Plataforma de Seguridad y Monitoreo de Bases de Datos

## Descripción del proyecto

**DB-SHIELD** es una plataforma web diseñada para proteger, administrar y monitorear bases de datos. Su principal objetivo es fortalecer la seguridad mediante la inspección de consultas SQL, el control de accesos, la auditoría de actividades y la detección de operaciones potencialmente peligrosas.

El sistema integra herramientas de monitoreo, notificaciones y análisis de datos, permitiendo centralizar la administración y supervisión de la seguridad.

## Funcionalidades principales

- **Gestión de usuarios:** administración de cuentas, roles, permisos y sesiones activas.
- **Protección SQL:** inspección y bloqueo de consultas que incumplen las políticas de seguridad.
- **Dashboard:** visualización de consultas seguras, ataques interceptados y rendimiento del sistema.
- **Administración de bases de datos:** gestión de conexiones y supervisión de consultas.
- **Reportes:** estadísticas de ataques, registros de seguridad e información histórica.
- **Bóveda de cuarentena:** consulta y administración de registros marcados para revisión.
- **Auditoría:** seguimiento de accesos, actividades y eventos de seguridad.
- **Observabilidad:** monitoreo del backend, logs, CPU, memoria y caché.

## Integraciones del sistema

| Herramienta | Funcionalidad |
|---|---|
| Grafana y Prometheus | Monitoreo de métricas mediante dashboards. |
| Redis | Administración de sesiones y caché. |
| Telegram | Notificaciones automáticas de eventos de seguridad. |
| Jira Cloud | Registro y seguimiento de incidencias. |
| Google Sign-In | Inicio de sesión mediante cuentas Google. |
| Power BI | Análisis de información y visualización de reportes. |

## Tecnologías utilizadas

El proyecto utiliza las siguientes tecnologías:

- **Frontend:** React y JavaScript.
- **Backend:** Java 21 y Spring Boot.
- **Base de datos:** PostgreSQL.
- **Proxy de seguridad:** Python.
- **Caché y sesiones:** Redis.
- **Monitoreo:** Grafana y Prometheus.
- **Despliegue:** Docker y Docker Compose.

## Arquitectura del proyecto

DB-SHIELD utiliza una arquitectura modular que separa la interfaz web, la lógica de negocio, la persistencia y los servicios externos.

El frontend permite interactuar con los módulos del sistema, mientras que el backend procesa las solicitudes y administra la información. El proxy SQL inspecciona las consultas que pasan por él, PostgreSQL almacena los registros y Redis gestiona las sesiones y la caché.

Además, Grafana y Prometheus permiten supervisar el rendimiento de los componentes.

## Instalación y ejecución

**1.** Copiar `.env.example` como `.env` y configurar las credenciales necesarias.

**2.** Validar la configuración de Docker:

```bash
docker compose config --quiet
```

**3.** Construir e iniciar los servicios:

```bash
docker compose up -d --build
```

**4.** Verificar el funcionamiento:

```bash
docker compose ps
python monitoring/check_live.py
```

**Acceso a la aplicación:** http://localhost

**Acceso a Grafana:** http://localhost:3000 (o el puerto definido en `GRAFANA_HOST_PORT`). También desde el botón **Abrir Grafana** en Observabilidad; su URL se configura con `VITE_GRAFANA_URL` en `.env` (dirección accesible desde el navegador). Usuario y contraseña: `GRAFANA_ADMIN_USER` / `GRAFANA_ADMIN_PASSWORD`. Para que el admin entre con su cuenta de Google: `GRAFANA_ADMIN_EMAIL` (su correo de Google), `GRAFANA_GOOGLE_ENABLED=true`, `GRAFANA_GOOGLE_CLIENT_SECRET` y la URI de redirección `<VITE_GRAFANA_URL>/login/google` registrada en Google Cloud. Solo pueden entrar cuentas que ya existen en Grafana (no se crean usuarios nuevos). Para usar el formulario de contraseña: `/login?disableAutoLogin=true`.

## Consideraciones de seguridad

DB-SHIELD registra eventos de seguridad y aplica controles sobre las consultas procesadas por el proxy. Sin embargo, las conexiones directas a la base de datos pueden evitar este mecanismo de protección.

Se recomienda configurar contraseñas seguras, revisar los permisos de los usuarios y proteger las credenciales de integración.


## Conclusión

**DB-SHIELD** proporciona una solución centralizada para la protección, administración y monitoreo de bases de datos. Mediante la integración de diferentes tecnologías, permite supervisar actividades, gestionar incidentes y mejorar el seguimiento de eventos de seguridad.

<!-- START_AUTOMATED_DOCS -->
## 📚 Documentación Técnica Integral del Sistema (Generación Automatizada)

> Sección generada por `scripts/generate_readme_docs.py` (workflow 05) a partir de `Diccionario de datos - DB-SHIELD.docx`. No la edites a mano: modifica el documento Word y el workflow actualizará el README.

---

### 1. 📖 Diccionario de Datos

#### Introducción

El presente diccionario de datos describe la estructura de la base de datos interna de DB-SHIELD, implementada en PostgreSQL 16. El esquema se versiona con Flyway mediante quince migraciones (V1__init_schema.sql a V15__notificaciones_telegram.sql), ubicadas en backend/src/main/resources/db/migration. Las tablas se distribuyen en dos esquemas: public, que contiene usuarios, auditoría e historial del proxy, y sistema, que contiene las conexiones a bases cliente y las integraciones.

La base interna no almacena los datos de las bases cliente: solo guarda la configuración para conectarse a ellas, las decisiones de seguridad y la evidencia de auditoría. Los registros en cuarentena permanecen en la base cliente, marcados con una columna bandera.

#### 1. Modelo Entidad-Relación

##### 1.1 Diseño Lógico

El diseño lógico relaciona a los usuarios con las bases de datos cliente que registran, con las amenazas o incidentes detectados y con la bitácora de auditoría que registra sus acciones.

**Tabla 2.** *Entidades y relaciones del diseño lógico*

| Entidad | Descripción | Relaciones principales |
|---|---|---|
| Usuario | Cuenta con rol ADMIN_DBA o USER. | Registra conexiones (1:N); es responsable de conexiones (N:M); configura Jira y Telegram (1:0..1); posee claves API, dashboards y tickets (1:N). |
| Conexión a base cliente | Parámetros cifrados para acceder a una base PostgreSQL o MySQL. | Pertenece a un usuario; tiene claves API, responsables, notificaciones y eventos del proxy. |
| Evento del proxy | Decisión permitida o bloqueada sobre una sentencia. | Se asocia lógicamente a una conexión. |
| Evento de auditoría | Acción registrada con hash encadenado. | Se encadena con el evento anterior; la cabecera apunta al último. |
| Integración | Configuración y registros de Jira, Telegram y Power BI. | Pertenece a un usuario. |

##### 1.2 Diseño Físico

El diseño físico muestra las trece tablas creadas por las migraciones, con sus tipos de datos, claves primarias, claves foráneas y restricciones de unicidad.

**Figura 1.** *Diagrama entidad-relación físico de la base interna*

![Diagrama entidad-relación físico de la base interna](docs/diccionario/figura-1.png)

> *Nota.* Elaboración propia a partir de las migraciones Flyway V1–V15 y de las entidades JPA del backend.

**Tabla 3.** *Resumen de tablas de la base interna*

| Esquema | Tabla | Migración | Propósito |
|---|---|---|---|
| public | users | V1, V3 | Cuentas de usuario y roles. |
| public | audit_logs | V2, V8, V10 | Bitácora de auditoría con hash encadenado. |
| public | audit_chain_head | V8 | Cabecera de la cadena de auditoría. |
| public | proxy_history_events | V9 | Historial de decisiones del proxy SQL. |
| sistema | conexiones_bases_datos | V4, V5, V6 | Conexiones a bases de datos cliente. |
| sistema | claves_api | V7, V11 | Claves de integración para consultas y reportes. |
| sistema | dashboards_power_bi | V12 | Dashboards de Power BI embebidos por usuario. |
| sistema | jira_config | V13, V14 | Configuración de Jira Cloud por usuario. |
| sistema | jira_tickets | V13, V14 | Tickets creados en Jira. |
| sistema | telegram_vinculos | V15 | Vinculación de usuarios con chats de Telegram. |
| sistema | telegram_codigos | V15 | Códigos temporales de vinculación con Telegram. |
| sistema | responsables_conexion | V15 | Usuarios responsables de cada conexión. |
| sistema | notificaciones_historial | V15 | Historial de notificaciones enviadas. |

#### 2. Diccionario de Datos

##### 2.1 Tablas

###### 2.1.1 Tabla: public.users

**Tabla 4.** *Estructura de la tabla users*

| Campo | Tipo | Longitud | Restricciones | Descripción |
|---|---|---|---|---|
| id | BIGSERIAL | - | PRIMARY KEY | Identificador único del usuario. |
| username | VARCHAR | 100 | NOT NULL, UNIQUE | Nombre de usuario o correo; referenciado por las tablas del esquema sistema. |
| password | VARCHAR | 255 | NOT NULL | Contraseña cifrada con BCrypt. |
| full_name | VARCHAR | 150 | NULLABLE | Nombre completo. |
| country | VARCHAR | 100 | NULLABLE | País. |
| city | VARCHAR | 100 | NULLABLE | Ciudad. |
| phone | VARCHAR | 20 | NULLABLE | Teléfono. |
| role | VARCHAR | 20 | NOT NULL | Rol del usuario (ADMIN_DBA o USER). |
| is_active | BOOLEAN | - | DEFAULT TRUE | Indica si la cuenta está activa o suspendida. |
| google_subject | VARCHAR | 255 | UNIQUE, NULLABLE | Identificador de la cuenta de Google vinculada. |
| ban_reason | VARCHAR | 255 | NULLABLE | Motivo de la suspensión. |
| banned_at | TIMESTAMP | - | NULLABLE | Fecha y hora de la suspensión. |

> *Nota.* Las columnas google_subject, ban_reason y banned_at se declaran en la entidad JPA UserEntity y las crea Hibernate (ddl-auto: update); no forman parte de las migraciones Flyway. La longitud de 255 corresponde al valor por defecto de JPA. Incorporarlas a una migración explícita.

###### 2.1.2 Tabla: public.audit_logs

**Tabla 5.** *Estructura de la tabla audit_logs*

| Campo | Tipo | Longitud | Restricciones | Descripción |
|---|---|---|---|---|
| id | BIGSERIAL | - | PRIMARY KEY | Identificador secuencial del evento. |
| timestamp | TIMESTAMP | - | NOT NULL | Fecha y hora del evento. |
| username | VARCHAR | 50 | NOT NULL | Usuario que originó la acción. |
| action | VARCHAR | 100 | NOT NULL | Código de la acción (por ejemplo, LOGIN, USER_SAVE_PRE, PURGE_THREAT_PRE). |
| details | TEXT | - | NULLABLE | Detalle de la acción. |
| previous_hash | VARCHAR | 64 | NOT NULL | Hash SHA-256 del evento anterior. |
| hash | VARCHAR | 64 | NOT NULL, UNIQUE | Hash SHA-256 del evento actual. |
| hash_version | INTEGER | - | NOT NULL, DEFAULT 1 | Versión del algoritmo de hash (1: concatenación; 2: serialización JSON). |

> *Nota.* El disparador audit_logs_append_only (V10) rechaza toda operación UPDATE o DELETE con el código de error 42501.

###### 2.1.3 Tabla: public.audit_chain_head

**Tabla 6.** *Estructura de la tabla audit_chain_head*

| Campo | Tipo | Longitud | Restricciones | Descripción |
|---|---|---|---|---|
| id | INTEGER | - | PRIMARY KEY | Identificador fijo de la cabecera (valor 1). |
| last_id | BIGINT | - | NOT NULL | Identificador del último evento de auditoría. |
| last_hash | VARCHAR | 64 | NOT NULL | Hash del último evento; valor inicial de 64 ceros. |

> *Nota.* La fila se bloquea de forma pesimista durante cada inserción en audit_logs para serializar el encadenamiento.

###### 2.1.4 Tabla: public.proxy_history_events

**Tabla 7.** *Estructura de la tabla proxy_history_events*

| Campo | Tipo | Longitud | Restricciones | Descripción |
|---|---|---|---|---|
| id | VARCHAR | 36 | PRIMARY KEY | UUID del evento, usado para reintentos idempotentes. |
| timestamp | TIMESTAMPTZ | - | NOT NULL, INDEX | Fecha y hora de la decisión. |
| connection_id | BIGINT | - | NULLABLE, INDEX | Identificador lógico de la conexión (sin clave foránea). |
| database_name | VARCHAR | 255 | NOT NULL | Base de datos destino. |
| database_user | VARCHAR | 255 | NOT NULL | Usuario de la base de datos. |
| origin | VARCHAR | 255 | NULLABLE | Origen observado de la conexión. |
| decision | VARCHAR | 255 | NOT NULL | Decisión de la política: allowed o blocked. |
| rule | VARCHAR | 255 | NULLABLE | Regla aplicada cuando la sentencia se bloquea. |

> *Nota.* No se almacena el texto SQL, los valores ni las contraseñas. Índices: idx_proxy_history_time (timestamp) e idx_proxy_history_connection (connection_id, timestamp).

###### 2.1.5 Tabla: sistema.conexiones_bases_datos

**Tabla 8.** *Estructura de la tabla conexiones_bases_datos*

| Campo | Tipo | Longitud | Restricciones | Descripción |
|---|---|---|---|---|
| id | BIGSERIAL | - | PRIMARY KEY | Identificador de la conexión. |
| propietario | VARCHAR | 100 | NOT NULL, FOREIGN KEY → users(username) | Usuario que registró la conexión. |
| nombre | VARCHAR | 255 | NOT NULL | Nombre de la base de datos cliente. |
| host | VARCHAR | 255 | NOT NULL | Servidor de la base de datos. |
| puerto | INTEGER | - | NOT NULL, CHECK 1–65535 | Puerto del servidor. |
| motor | VARCHAR | 20 | NOT NULL, CHECK (POSTGRES, MYSQL) | Motor de base de datos. |
| usuario_conexion | VARCHAR | 255 | NOT NULL | Usuario de la base cliente. |
| contrasena_cifrada | TEXT | - | NOT NULL | Contraseña cifrada con AES/GCM. |
| activa | BOOLEAN | - | NOT NULL, DEFAULT TRUE | Estado de la conexión. |
| ssl_habilitado | BOOLEAN | - | NOT NULL, DEFAULT FALSE | Indica si la conexión usa SSL. |
| certificado_ca_pem | TEXT | - | NULLABLE | Certificado de la autoridad (CA) en formato PEM. |
| certificado_ca_nombre | VARCHAR | 255 | NULLABLE | Nombre del archivo del certificado. |
| puerto_proxy | INTEGER | - | UNIQUE, NULLABLE | Puerto asignado en el proxy SQL. |

> *Nota.* Restricción única compuesta: (propietario, host, puerto, nombre).

###### 2.1.6 Tabla: sistema.claves_api

**Tabla 9.** *Estructura de la tabla claves_api*

| Campo | Tipo | Longitud | Restricciones | Descripción |
|---|---|---|---|---|
| id | BIGSERIAL | - | PRIMARY KEY | Identificador de la clave. |
| propietario | VARCHAR | 100 | NOT NULL, FOREIGN KEY → users(username) | Usuario dueño de la clave. |
| conexion_id | BIGINT | - | NULLABLE, FOREIGN KEY → conexiones_bases_datos(id) ON DELETE CASCADE | Conexión asociada (solo para el alcance CONSULTAS). |
| nombre | VARCHAR | 100 | NOT NULL | Nombre descriptivo. |
| huella | CHAR | 64 | NOT NULL, UNIQUE | Hash SHA-256 de la clave; la clave en claro no se almacena. |
| prefijo | VARCHAR | 16 | NOT NULL | Prefijo visible para identificar la clave. |
| permite_escritura | BOOLEAN | - | NOT NULL, DEFAULT FALSE | Autoriza operaciones de escritura. |
| activa | BOOLEAN | - | NOT NULL, DEFAULT TRUE | Estado de la clave. |
| creada | TIMESTAMPTZ | - | NOT NULL, DEFAULT CURRENT_TIMESTAMP | Fecha de creación. |
| vence | TIMESTAMPTZ | - | NOT NULL, DEFAULT +30 días | Fecha de vencimiento. |
| alcance | VARCHAR | 20 | NOT NULL, DEFAULT CONSULTAS | Alcance de la clave: CONSULTAS o REPORTES. |

> *Nota.* Restricción claves_api_alcance_chk: una clave CONSULTAS requiere conexión; una clave REPORTES no tiene conexión ni permite escritura.

###### 2.1.7 Tabla: sistema.dashboards_power_bi

**Tabla 10.** *Estructura de la tabla dashboards_power_bi*

| Campo | Tipo | Longitud | Restricciones | Descripción |
|---|---|---|---|---|
| id | BIGSERIAL | - | PRIMARY KEY | Identificador del dashboard. |
| propietario | VARCHAR | 100 | NOT NULL, FOREIGN KEY → users(username) ON DELETE CASCADE, INDEX | Usuario dueño. |
| nombre | VARCHAR | 100 | NOT NULL | Nombre del dashboard. |
| url_insercion | VARCHAR | 1000 | NOT NULL, CHECK | URL de inserción de app.powerbi.com o app.fabric.microsoft.com. |
| creado | TIMESTAMPTZ | - | NOT NULL, DEFAULT CURRENT_TIMESTAMP | Fecha de registro. |

###### 2.1.8 Tabla: sistema.jira_config

**Tabla 11.** *Estructura de la tabla jira_config*

| Campo | Tipo | Longitud | Restricciones | Descripción |
|---|---|---|---|---|
| propietario | VARCHAR | 100 | PRIMARY KEY, FOREIGN KEY → users(username) ON DELETE CASCADE | Usuario configurado (relación 1:1). |
| sitio | VARCHAR | 200 | NOT NULL, CHECK https://*.atlassian.net | URL del sitio de Jira Cloud. |
| correo | VARCHAR | 200 | NOT NULL | Correo de la cuenta de Jira. |
| token_cifrado | TEXT | - | NOT NULL | Token de API cifrado. |
| proyecto | VARCHAR | 20 | NOT NULL, CHECK ^[A-Z][A-Z0-9_]{1,9}$ | Clave del proyecto de Jira. |
| tipo_issue_id | VARCHAR | 30 | NOT NULL | Identificador del tipo de incidencia. |
| tipo_issue_nombre | VARCHAR | 100 | NOT NULL | Nombre del tipo de incidencia. |
| activo | BOOLEAN | - | NOT NULL, DEFAULT TRUE | Estado de la integración. |
| eventos_ataques | BOOLEAN | - | NOT NULL, DEFAULT TRUE | Crear tickets por ataques bloqueados. |
| eventos_cuarentena | BOOLEAN | - | NOT NULL, DEFAULT TRUE | Crear tickets por registros en cuarentena. |
| eventos_fallas | BOOLEAN | - | NOT NULL, DEFAULT TRUE | Crear tickets por fallas operativas (V14). |
| asignado_correo | VARCHAR | 200 | NULLABLE | Correo del responsable asignado (V14). |
| asignado_id | VARCHAR | 128 | NULLABLE | Identificador de la cuenta asignada (V14). |
| asignado_nombre | VARCHAR | 200 | NULLABLE | Nombre del responsable asignado (V14). |
| ultimo_evento | TIMESTAMPTZ | - | NOT NULL, DEFAULT CURRENT_TIMESTAMP | Último evento procesado. |
| ultimo_ok | TIMESTAMPTZ | - | NULLABLE | Última comunicación exitosa. |
| ultimo_error | VARCHAR | 500 | NULLABLE | Último error registrado. |
| creado | TIMESTAMPTZ | - | NOT NULL, DEFAULT CURRENT_TIMESTAMP | Fecha de creación. |
| actualizado | TIMESTAMPTZ | - | NOT NULL, DEFAULT CURRENT_TIMESTAMP | Fecha de actualización. |

###### 2.1.9 Tabla: sistema.jira_tickets

**Tabla 12.** *Estructura de la tabla jira_tickets*

| Campo | Tipo | Longitud | Restricciones | Descripción |
|---|---|---|---|---|
| id | BIGSERIAL | - | PRIMARY KEY | Identificador interno. |
| propietario | VARCHAR | 100 | NOT NULL, FOREIGN KEY → users(username) ON DELETE CASCADE | Usuario dueño del ticket. |
| clave_jira | VARCHAR | 40 | NOT NULL | Clave del ticket en Jira. |
| tipo | VARCHAR | 20 | NOT NULL, CHECK (ATAQUE, CUARENTENA, PRUEBA, FALLA) | Tipo de evento. |
| agrupacion | VARCHAR | 400 | NOT NULL | Clave para agrupar eventos repetidos en un mismo ticket. |
| titulo | VARCHAR | 255 | NOT NULL | Título del ticket. |
| repeticiones | INT | - | NOT NULL, DEFAULT 1 | Número de ocurrencias agrupadas. |
| estado | VARCHAR | 10 | NOT NULL, DEFAULT ABIERTO, CHECK (ABIERTO, CERRADO) | Estado del ticket. |
| motivo_cierre | VARCHAR | 30 | NULLABLE | Motivo de cierre (por ejemplo, RESTAURADO, CERRADO_EN_JIRA). |
| creado | TIMESTAMPTZ | - | NOT NULL, DEFAULT CURRENT_TIMESTAMP | Fecha de creación. |
| actualizado | TIMESTAMPTZ | - | NOT NULL, DEFAULT CURRENT_TIMESTAMP | Fecha de actualización. |

> *Nota.* Índice jira_tickets_agrupacion_idx (propietario, agrupacion, estado).

###### 2.1.10 Tabla: sistema.telegram_vinculos

**Tabla 13.** *Estructura de la tabla telegram_vinculos*

| Campo | Tipo | Longitud | Restricciones | Descripción |
|---|---|---|---|---|
| usuario | VARCHAR | 100 | PRIMARY KEY, FOREIGN KEY → users(username) ON DELETE CASCADE | Usuario vinculado (relación 1:1). |
| chat_id | VARCHAR | 32 | NOT NULL, UNIQUE, CHECK numérico | Identificador del chat de Telegram. |
| telegram_usuario | VARCHAR | 64 | NULLABLE | Nombre de usuario en Telegram. |
| alertas_personales | BOOLEAN | - | NOT NULL, DEFAULT TRUE | Recibir alertas de la propia cuenta. |
| alertas_bases | BOOLEAN | - | NOT NULL, DEFAULT TRUE | Recibir alertas de las bases a cargo. |
| vinculado | TIMESTAMPTZ | - | NOT NULL, DEFAULT CURRENT_TIMESTAMP | Fecha de vinculación. |

###### 2.1.11 Tabla: sistema.telegram_codigos

**Tabla 14.** *Estructura de la tabla telegram_codigos*

| Campo | Tipo | Longitud | Restricciones | Descripción |
|---|---|---|---|---|
| codigo_hash | CHAR | 64 | PRIMARY KEY | Hash del código de vinculación. |
| usuario | VARCHAR | 100 | NOT NULL, FOREIGN KEY → users(username) ON DELETE CASCADE, INDEX | Usuario que solicitó el código. |
| expira | TIMESTAMPTZ | - | NOT NULL | Fecha de expiración. |
| usado | TIMESTAMPTZ | - | NULLABLE | Fecha de uso del código. |
| creado | TIMESTAMPTZ | - | NOT NULL, DEFAULT CURRENT_TIMESTAMP | Fecha de creación. |

###### 2.1.12 Tabla: sistema.responsables_conexion

**Tabla 15.** *Estructura de la tabla responsables_conexion*

| Campo | Tipo | Longitud | Restricciones | Descripción |
|---|---|---|---|---|
| conexion_id | BIGINT | - | PRIMARY KEY (compuesta), FOREIGN KEY → conexiones_bases_datos(id) ON DELETE CASCADE | Conexión asignada. |
| usuario | VARCHAR | 100 | PRIMARY KEY (compuesta), FOREIGN KEY → users(username) ON DELETE CASCADE, INDEX | Usuario responsable. |
| asignado_por | VARCHAR | 100 | NULLABLE | Administrador que realizó la asignación. |
| creado | TIMESTAMPTZ | - | NOT NULL, DEFAULT CURRENT_TIMESTAMP | Fecha de asignación. |

> *Nota.* Tabla asociativa que resuelve la relación de muchos a muchos entre usuarios y conexiones.

###### 2.1.13 Tabla: sistema.notificaciones_historial

**Tabla 16.** *Estructura de la tabla notificaciones_historial*

| Campo | Tipo | Longitud | Restricciones | Descripción |
|---|---|---|---|---|
| id | BIGSERIAL | - | PRIMARY KEY | Identificador de la notificación. |
| evento_id | VARCHAR | 120 | NOT NULL, INDEX | Identificador del evento de origen. |
| tipo | VARCHAR | 40 | NOT NULL | Tipo de evento notificado. |
| gravedad | VARCHAR | 10 | NOT NULL, CHECK (INFO, WARNING, CRITICAL) | Gravedad. |
| canal | VARCHAR | 20 | NOT NULL, DEFAULT TELEGRAM | Canal de envío. |
| destino | VARCHAR | 10 | NOT NULL, CHECK (USUARIO, ADMIN) | Tipo de destinatario. |
| destinatario | VARCHAR | 100 | NULLABLE, FOREIGN KEY → users(username) ON DELETE SET NULL | Usuario destinatario. |
| conexion_id | BIGINT | - | NULLABLE, FOREIGN KEY → conexiones_bases_datos(id) ON DELETE SET NULL | Conexión relacionada. |
| estado | VARCHAR | 10 | NOT NULL, DEFAULT PENDIENTE, CHECK (PENDIENTE, ENVIADA, FALLIDA) | Estado del envío. |
| error | VARCHAR | 300 | NULLABLE | Mensaje de error del envío. |
| creado | TIMESTAMPTZ | - | NOT NULL, DEFAULT CURRENT_TIMESTAMP | Fecha de creación. |
| actualizado | TIMESTAMPTZ | - | NOT NULL, DEFAULT CURRENT_TIMESTAMP | Fecha de actualización. |

> *Nota.* Índices: notificaciones_historial_creado_idx (creado DESC), notificaciones_historial_destinatario_idx (destinatario, creado DESC) y notificaciones_historial_evento_idx (evento_id).

##### 2.2 Funciones y Disparadores

**Tabla 17.** *Objetos programables de la base interna*

| Objeto | Tipo | Definición | Propósito |
|---|---|---|---|
| reject_audit_mutation() | Función PL/pgSQL | RAISE EXCEPTION ... USING ERRCODE = '42501' | Rechazar modificaciones sobre la bitácora. |
| audit_logs_append_only | Disparador | BEFORE UPDATE OR DELETE ON audit_logs FOR EACH ROW | Garantizar que audit_logs sea de solo inserción. |

##### 2.3 Relaciones

**Tabla 18.** *Relaciones entre tablas*

| Tabla origen | Tabla destino | Cardinalidad | Acción ON DELETE |
|---|---|---|---|
| users | conexiones_bases_datos | 1:N | Sin acción (restringe) |
| users | claves_api | 1:N | Sin acción (restringe) |
| conexiones_bases_datos | claves_api | 1:N (opcional) | CASCADE |
| users | dashboards_power_bi | 1:N | CASCADE |
| users | jira_config | 1:0..1 | CASCADE |
| users | jira_tickets | 1:N | CASCADE |
| users | telegram_vinculos | 1:0..1 | CASCADE |
| users | telegram_codigos | 1:N | CASCADE |
| users y conexiones_bases_datos | responsables_conexion | N:M | CASCADE |
| users | notificaciones_historial | 1:N | SET NULL |
| conexiones_bases_datos | notificaciones_historial | 1:N | SET NULL |
| conexiones_bases_datos | proxy_history_events | 1:N lógica | Sin clave foránea |

#### 3. DTO Principales (Data Transfer Objects)

**Tabla 19.** *DTO de la API REST*

| DTO | Propósito | Campos principales |
|---|---|---|
| LoginRequest | Solicitud de inicio de sesión | username, password |
| RegisterRequest | Registro de una cuenta nueva | email, password, fullName, country, city, phone |
| AuthResponse | Respuesta de autenticación | token, role |
| CreateUserRequest | Creación de usuarios por el administrador | username, password, role |
| UserDto | Representación de un usuario en la API | id, username, role, isActive, fullName, country, city, banReason, phone |

#### 4. Constantes del Sistema

##### 4.1 Roles del Sistema

**Tabla 20.** *Roles*

| Valor | Descripción |
|---|---|
| ADMIN_DBA | Administrador de la plataforma. |
| USER | Usuario responsable de sus bases de datos; rol por defecto al registrarse. |

##### 4.2 Motores de Base de Datos

**Tabla 21.** *Motores soportados*

| Valor | Descripción |
|---|---|
| POSTGRES | PostgreSQL; admite protección por proxy. |
| MYSQL | MySQL; conexión JDBC sin proxy. |

##### 4.3 Decisiones y Reglas del Proxy SQL

**Tabla 22.** *Valores de decisión y reglas de bloqueo*

| Campo | Valores |
|---|---|
| decision | allowed, blocked |
| rule | TAUTOLOGIA_OR, UNION_NO_PERMITIDO, ESCRITURA_SIN_FILTRO, ESCRITURA_CATALOGO_NO_PERMITIDA, CREACION_NO_PERMITIDA, FUNCION_PELIGROSA, CAMBIO_SEGURIDAD_NO_PERMITIDO, OPERACION_NO_PERMITIDA, PROTOCOLO_NO_PERMITIDO, INICIO_NO_PERMITIDO |

> *Nota.* Reglas tomadas de ReportService. La lista completa de reglas emitidas por sql-proxy/policy.py.

##### 4.4 Acciones de Auditoría

**Tabla 23.** *Acciones registradas en audit_logs (selección)*

| Acción | Origen |
|---|---|
| LOGIN, LOGIN_FAILED, REGISTER_PRE, THREAT_DETECTED | Autenticación |
| GOOGLE_LOGIN, GOOGLE_LINK | Inicio de sesión con Google |
| USER_SAVE_PRE, USER_DISABLE_PRE | Gestión de usuarios |
| RESTORE_THREAT_PRE, PURGE_THREAT_PRE | Cuarentena |
| JIRA_CONFIGURED, JIRA_DISCONNECTED | Integración con Jira |
| POWERBI_DASHBOARD_ADDED, POWERBI_DASHBOARD_REMOVED | Power BI |
| TELEGRAM_VINCULADO, TELEGRAM_DESVINCULADO, TELEGRAM_TEST, TELEGRAM_TEST_PRE | Telegram |
| RESPONSABLE_ASIGNADO, RESPONSABLE_RETIRADO | Responsables de conexión |
| CACHE_EVICT_PRE | Observabilidad |

> *Nota.* El sufijo PRE identifica eventos que registran la intención antes de ejecutar la operación.

##### 4.5 Otros Dominios de Valores

**Tabla 24.** *Dominios de valores de las integraciones*

| Tabla.campo | Valores |
|---|---|
| claves_api.alcance | CONSULTAS, REPORTES |
| jira_tickets.tipo | ATAQUE, CUARENTENA, PRUEBA, FALLA |
| jira_tickets.estado | ABIERTO, CERRADO |
| notificaciones_historial.gravedad | INFO, WARNING, CRITICAL |
| notificaciones_historial.destino | USUARIO, ADMIN |
| notificaciones_historial.estado | PENDIENTE, ENVIADA, FALLIDA |

#### 5. Tipos de Datos Utilizados en Java (Equivalencias)

**Tabla 25.** *Equivalencias entre tipos de PostgreSQL y Java*

| Tipo PostgreSQL | Tipo Java | Ejemplo de uso |
|---|---|---|
| BIGSERIAL / BIGINT | Long / long | UserEntity.id, AuditChainHead.lastId |
| INTEGER | int / Integer | DatabaseConnectionEntity.port, proxyPort |
| VARCHAR / CHAR / TEXT | String | username, hash, encryptedPassword |
| BOOLEAN | boolean | active, sslEnabled |
| TIMESTAMP | LocalDateTime | AuditLogEntity.timestamp |
| TIMESTAMPTZ | Instant | ProxyHistoryEvent.timestamp |
| VARCHAR con CHECK | enum (Role, DbType) | role, motor |

#### Referencias

PostgreSQL Global Development Group. (s.f.). PostgreSQL 16 documentation. Recuperado el 14 de noviembre de 2026, de https://www.postgresql.org/docs/16/

Redgate Software. (s.f.). Flyway documentation. Recuperado el 14 de noviembre de 2026, de https://documentation.red-gate.com/flyway

---

### 2. 🧩 Diagrama de Clases (Arquitectura Hexagonal)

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

### 3. 🏗️ Diagrama de Componentes del Sistema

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

### 4. 🚢 Diagrama de Despliegue de Infraestructura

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
