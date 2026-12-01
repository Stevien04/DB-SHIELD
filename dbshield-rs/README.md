# DB-Shield 2.0 (Rust)

DB-Shield corre **en la infraestructura del usuario**: dentro del motor de su base (extensión de
PostgreSQL o plugin de MySQL) o, cuando el proveedor no permite instalar nada (RDS, Azure,
Aiven…), en un agente en su nube. db-shield.lat solo recibe las alertas y las muestra en el panel
(**Protección**). Ninguna de estas piezas necesita puertos de entrada: todas avisan por HTTPS
saliente.

| Pieza | Qué es |
|---|---|
| `core/` (`dbshield-core`) | El núcleo con las 10 reglas. Se escriben una sola vez y sirven para PostgreSQL, MySQL, MariaDB y SQLite. |
| `agent/` (`dbshield-agent`) | El agente que se pone delante de **PostgreSQL, MySQL o MariaDB**, sea una base propia o una DBaaS. Reemplaza al proxy Python `sql-proxy/`. |
| `pg_extension/` (`dbshield`) | La extensión de PostgreSQL 15, 16 y 17 (pgrx): protege la base desde dentro del motor y avisa a db-shield.lat con un proceso de fondo. Es un proyecto aparte; ver [pg_extension/README.md](pg_extension/README.md). |
| `mysql_plugin/` (`dbshield.so`) | El plugin de MySQL 8.0 y 8.4 (API de auditoría): bloquea dentro del motor y avisa a db-shield.lat. Ver [mysql_plugin/README.md](mysql_plugin/README.md). |
| `uplink/` (`dbshield-uplink`) | El enlace HTTPS saliente con db-shield.lat que comparten el agente, la extensión y el plugin. |
| `ffi/` (`libdbshield_ffi`) | El núcleo como librería C, para los SDK. El primero es el de Java/Spring Boot: [sdk/java](../sdk/java/README.md). |

## Cómo decide el núcleo

```
SQL ─► analizador del motor ─► hechos comunes ─► 10 reglas ─► decisión
        PostgreSQL: libpg_query (el mismo que pglast)
        MySQL/MariaDB: sqlparser
```

Las reglas leen solo "hechos": tipo de sentencia, si hay escritura con o sin `WHERE`, si se usa `UNION`, si una rama del `OR` es siempre verdadera, qué funciones se llaman y qué variables se cambian. De un motor a otro solo cambian el traductor y el perfil (`rules.rs`): la lista de funciones peligrosas, los esquemas de sistema y las variables sensibles.

| Regla | PostgreSQL | MySQL / MariaDB |
|---|---|---|
| `TAUTOLOGIA_OR` | `OR 1=1`, `OR 'a'='a'`, `OR true` | lo mismo, también con `\|\|` |
| `FUNCION_PELIGROSA` | `pg_sleep`, `pg_read_file`, `dblink`... | `SLEEP`, `BENCHMARK`, `LOAD_FILE`... |
| `ESCRITURA_CATALOGO_NO_PERMITIDA` | `pg_catalog`, `information_schema`, `pg_*` | `mysql`, `information_schema`, `performance_schema`, `sys` |
| `SQL_INVALIDO` | lo que no se puede analizar | además, los comentarios ejecutables `/*! */` y `/*M! */` |

El resto de reglas es igual en todos los motores.

## MySQL y MariaDB con el agente

MySQL y MariaDB usan el mismo protocolo, así que un mismo módulo del agente (`agent/src/mysql.rs`) sirve para los dos. El agente reconoce MariaDB por la versión que anuncia el servidor y lo registra en los eventos como `"engine":"mariadb"`.

- **Autenticación.** Se reenvía tal cual: `mysql_native_password`, `caching_sha2_password` y `ed25519`. El agente nunca ve la contraseña en claro.
- **Revisión.** `COM_QUERY` y `COM_STMT_PREPARE` se revisan con el dialecto MySQL del núcleo. Si una consulta es peligrosa, **el agente responde él mismo** con `ERROR 1227 (42000): DB-Shield bloqueó la consulta. Regla: …`, y el motor nunca la recibe. La sesión sigue abierta.
- **Comandos sin SQL.** `PING`, `STMT_EXECUTE`, `STMT_CLOSE`, `RESET_CONNECTION` y similares pasan sin cambios. `CHANGE_USER`, los de replicación (`BINLOG_DUMP`), `KILL` y `SHUTDOWN` se rechazan.
- **Atributos de consulta.** El agente oculta `CLIENT_QUERY_ATTRIBUTES` en los dos sentidos, para que el SQL que revisa sea exactamente el que ejecutaría el motor.
- **TLS.** Hacia el cliente no se ofrece; el acceso externo va por túnel SSH, como en PostgreSQL. Hacia una base en la nube (una ruta) siempre se usa TLS con el certificado verificado, y el agente renumera los paquetes de la autenticación.

### Cómo activarlo

**MySQL o MariaDB propio:**

```bash
# En el .env del compose. El agente escucha en 3306 dentro de la red y en 127.0.0.1:3307 en el host.
DBSHIELD_MYSQL_UPSTREAM=demo-mysql
```

**MySQL o MariaDB en la nube:** en la web, la conexión MySQL con SSL tiene ahora el botón para habilitar su proxy, igual que PostgreSQL. El backend publica la ruta con `"engine":"mysql"`.

**Clientes:**

- `caching_sha2_password` (el método por defecto de MySQL 8), en el primer inicio de sesión sin TLS, necesita la clave pública del servidor: `mysql --get-server-public-key`, o `allowPublicKeyRetrieval=true` en Connector/J.
- Si la aplicación exige TLS hasta el agente (`ssl-mode=REQUIRED`), usa el túnel SSH.

### Prueba

```bash
agent/test/mysql_integration.sh dbshield-agent:2.0.0
```

La prueba levanta MySQL 8 (con su propia CA, para probar la ruta TLS) y MariaDB 11, y hace 32 comprobaciones:

- consultas legítimas y ataques (`OR 1=1`, `||`, `UNION`, `SLEEP`, `BENCHMARK`, `/*! */`, `/*M! */`, varias sentencias con `DROP`);
- contraseña incorrecta;
- sentencias preparadas con `mysql-connector-python`;
- el contexto `@dbshield_usuario_app`;
- la ruta TLS: la conexión usa TLS de verdad, rechaza otro usuario y rechaza el cambio de base;
- los eventos: motor correcto y sin SQL.

### Qué no cubre

- **MariaDB dentro del motor.** Para MySQL 8.0 y 8.4 está el plugin (`mysql_plugin/`). El plugin de auditoría de MariaDB solo observa y no puede bloquear, así que en MariaDB la protección es el agente.
- **SQLite.** Lo cubre el SDK ([sdk/java](../sdk/java/README.md)), porque SQLite vive dentro de la aplicación y no tiene red: el núcleo tiene un perfil SQLite (bloquea `PRAGMA`, `ATTACH`, `load_extension`, escrituras en `sqlite_*`).
- **`sql_mode`.** Cambiarlo cuenta como `CAMBIO_SEGURIDAD_NO_PERMITIDO`, porque `ANSI_QUOTES`, `NO_BACKSLASH_ESCAPES` o `PIPES_AS_CONCAT` cambian cómo se interpreta el SQL. Un ORM que lo cambie al conectarse necesita que el DBA lo fije en el servidor.

## Contexto de la aplicación (usuario e IP real)

La aplicación del cliente puede declarar quién hizo la consulta y desde dónde. Hay dos formas:

```sql
-- Para toda la sesión (en MySQL: SET @dbshield_usuario_app = '...')
SET dbshield.usuario_app = 'maria@empresa.com';
SET dbshield.ip_cliente  = '190.45.10.20';

-- Para una sola consulta (es lo que añade el SDK)
/* dbshield: usuario='maria@empresa.com', ip='190.45.10.20', ruta='/buscar' */ SELECT ...
```

Estos datos los declara la aplicación, así que se guardan aparte (`appUser`, `clientIp`, `appRoute`). El usuario de base de datos y la IP de la conexión se registran siempre.

## Paquetes para el usuario

`./package.sh` arma lo que el panel ofrece en `https://db-shield.lat/descargas/`: la extensión
para PostgreSQL 15, 16 y 17 (Debian/Ubuntu), el plugin para MySQL 8, la imagen del agente y su
`docker-compose`. `test/engine_e2e.sh` prueba de punta a punta una extensión y un plugin
"del usuario" que bloquean y avisan a un backend real (32 comprobaciones; `--keep` deja el
panel de prueba en `http://127.0.0.1:8088`).

## Compilar y probar

En el equipo no hace falta tener Rust instalado: Docker basta.

```bash
docker build -t dbshield-agent:2.0.0 .
```

La imagen ejecuta `cargo test` antes de compilar el agente. En desarrollo, con Rust instalado:

```bash
cargo test --workspace
cargo run -p dbshield-core --example inspect < consultas.txt          # PostgreSQL
cargo run -p dbshield-core --example inspect mysql < consultas.txt    # MySQL
```

## Caché de decisiones y pool de conexiones

**Caché de decisiones (agente y SDK).** Una aplicación repite casi siempre las mismas
consultas preparadas. El núcleo recuerda la decisión de cada una ("permitida" o "regla X")
y no vuelve a analizarla. Guarda solo la decisión, bajo una huella de 128 bits con claves
aleatorias del proceso: nunca el SQL ni datos de la aplicación.

- El comentario de contexto del SDK al inicio no cuenta para la huella, así que la misma
  consulta de 500 usuarios distintos ocupa una sola entrada.
- No se guardan las consultas `SET dbshield.*`, porque llevan datos de la aplicación.
- El tamaño está acotado en dos generaciones: 10 000 decisiones por defecto. Un ataque con
  miles de consultas distintas solo vacía la caché; no hace crecer la memoria.
- Agente: `DECISION_CACHE_SIZE` (0 la desactiva). Métricas
  `dbshield_proxy_decision_cache_total{result="hit|miss"}` y
  `dbshield_proxy_decision_cache_entries`.
- SDK: `DBSHIELD_DECISION_CACHE_SIZE` y `SqlInspector.cacheStats()`.

Con una carga repetitiva (4 plantillas, 500 usuarios, 200 000 consultas) la decisión baja
de unos 11 µs a 0,13 µs por consulta:

```bash
cargo run --release -p dbshield-core --example cache_bench
```

**Por qué el agente no tiene pool hacia la base.** El agente deja pasar la autenticación tal
cual y nunca conoce las contraseñas. Un pool compartido entre clientes (como PgBouncer)
obligaría a guardarlas y a autenticar en nombre de otros. Es una decisión de seguridad
deliberada. El pool está en el backend, que sí tiene las credenciales de cada conexión
registrada (ver `ClientConnectionPools`); la aplicación del cliente usa su propio pool,
como Hikari.

## Detección por logs del proveedor (respaldo)

El agente solo ve lo que pasa por él. Si alguien llega directo a la base (desde la consola
del proveedor, desde una IP que quedó permitida o con credenciales filtradas), los logs de
la base lo muestran. DB-Shield los revisa con el mismo núcleo y avisa de dos cosas:

- **Consultas que incumplen una regla.** El agente nunca deja que una consulta bloqueada
  llegue a la base, así que si una aparece en el log, entró por otro camino.
- **Conexiones desde un origen que no es DB-Shield** (regla `CONEXION_DIRECTA`). Se activa
  al definir `DBSHIELD_EGRESS_IPS` con las IPs públicas del VPS.

Llega tarde (la consulta ya se ejecutó), así que es **detección, no bloqueo**. La alerta sale
como "Fuera de DB-Shield (logs del proveedor)", con severidad crítica. El SQL del log se
analiza en memoria y se descarta; solo se guardan la regla, el usuario, la base y el origen.

```text
Proveedor ──► reenviador ──► POST /api/v1/provider-logs/ingest/{id} ──► backend ──► agente :9103
 (logs)       (Lambda,         X-API-Key: dbl_... (clave de logs)        (red interna, token del agente)
              Function, sink)                                             └► eventos → alerta
```

| Formato (`?format=`) | Qué lee |
|---|---|
| `postgres` (por defecto en PostgreSQL) | Log de PostgreSQL con o sin pgAudit: RDS/Aurora, Azure Flexible Server, Cloud SQL, propio |
| `mysql-general` (por defecto en MySQL) | `general_log` de MySQL/MariaDB (también el que RDS publica en CloudWatch) |
| `mysql-audit` | Plugin `server_audit` de MariaDB y RDS MySQL (CSV) |

El cuerpo puede ser texto plano o el JSON del proveedor. CloudWatch (`logEvents`), Azure
Monitor (`records[].properties.message`) y Cloud Logging (`textPayload`) se reconocen solos.
Máximo 8 MiB por lote.

**1. Crear una clave de logs** (por base; vence en un año, nunca ejecuta SQL):

```bash
curl -X POST https://<dbshield>/api/v1/provider-logs/keys -H "Authorization: Bearer <jwt>" \
     -H "Content-Type: application/json" -d '{"databaseId": 7, "name": "CloudWatch RDS"}'
```

**2. Activar los logs en el proveedor**:

- **AWS RDS PostgreSQL:** `pgaudit.log = 'read,write,function,ddl'` y `log_connections = 1`
  en el parameter group, y exportar el log `postgresql` a CloudWatch.
- **AWS RDS MySQL:** activar el log general o el audit, según el formato que se vaya a usar.
- **Azure:** la configuración de servidor `pgaudit.log` y una diagnostic setting hacia Event Hub.
- **Cloud SQL:** el flag `cloudsql.enable_pgaudit` y un sink de Cloud Logging hacia Pub/Sub.

**3. Reenviar los lotes.** Por ejemplo, una Lambda suscrita al log group:

```python
import base64, gzip, os, urllib.request
def handler(event, _):
    body = gzip.decompress(base64.b64decode(event["awslogs"]["data"]))   # JSON con logEvents
    req = urllib.request.Request(os.environ["DBSHIELD_URL"] + "/api/v1/provider-logs/ingest/" + os.environ["DB_ID"],
                                 data=body, method="POST", headers={"X-API-Key": os.environ["DBSHIELD_LOG_KEY"]})
    urllib.request.urlopen(req, timeout=20)
```

Los usuarios internos del proveedor (`rdsadmin`, `azure_superuser`, `cloudsqladmin`...) se
ignoran; la lista se cambia con `PROVIDER_LOG_IGNORE_USERS`. Para revisar un log guardado
sin registrar eventos:

```bash
docker run --rm -v "$PWD":/w dbshield-agent:2.0.0 dbshield-agent --scan-log /w/postgresql.log
```

La prueba `agent/test/provider_logs_integration.sh` levanta PostgreSQL 16 con pgAudit y
MySQL 8 con el log general, cada uno con el agente delante. Hace consultas por el agente y
directo a la base, y comprueba que solo lo directo aparece como hallazgo.

## Agente en la nube del cliente

El mismo agente se puede instalar dentro de la red del cliente, junto a su base. Habla con
DB-Shield solo por HTTPS saliente: pide sus rutas, envía sus eventos y su latido. Se
activa con `DBSHIELD_CONTROL_URL` y `DBSHIELD_AGENT_KEY` (ver `agent/src/uplink.rs`). La
guía de instalación (Docker Compose y Kubernetes) está en
[deploy/customer-agent](../deploy/customer-agent/README.md).

## Compatibilidad con la versión anterior

- El servicio se sigue llamando `sql-proxy` en Docker Compose. Mantiene los puertos 5432 y 15432-15463, las variables de entorno `UPSTREAM_HOST`, `UPSTREAM_PORT`, `LISTEN_PORT`, `METRICS_PORT` y `EVENTS_DIR`, y los archivos `pending-history/*.json`, `blocked.jsonl`, `status.json` y `routes.json`.
- Las métricas de Prometheus tienen los mismos nombres, así que los paneles de Grafana no cambian.
- `sql-proxy/test_integration.py` pasa completo contra el agente: protocolo simple y preparado, transacciones con rollback y contraseña incorrecta.
- Sobre 126 consultas, el núcleo decide igual que `sql-proxy/policy.py` en todas.
- Para volver al proxy Python basta con cambiar `build: ./dbshield-rs` por `build: ./sql-proxy` en `docker-compose.yml`.

## Alertas en tiempo real

Cuando el agente deja un evento, el backend lo detecta al instante con `WatchService`, sin consultar cada 2 segundos. Luego lo envía:

- a la web por SSE (`/api/v1/alerts/stream`, con un ticket de un solo uso);
- a Telegram;
- a Jira.

Un ADMIN_DBA ve todos los bloqueos. Los demás usuarios solo ven los de sus propias bases.
