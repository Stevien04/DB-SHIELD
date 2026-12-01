# Extensión `dbshield` para PostgreSQL

Es el caso A de la propuesta: la base está en un servidor propio y se protege a sí misma. Todo cliente pasa por la extensión, incluso si se conecta directo al puerto 5432 sin pasar por el agente: una aplicación, pgAdmin, HeidiSQL o psql.

```
Cualquier cliente ──► PostgreSQL 16
                      └─ extensión dbshield (Rust, pgrx)
                         1. Revisa cada sentencia del cliente ANTES de ejecutarla
                            (las mismas 10 reglas de dbshield-core)
                         2. Si es peligrosa: ERROR 42501 y no se ejecuta
                         3. Escribe el evento fuera de la transacción ──► backend ──► web (SSE), Telegram, Jira
```

## Cómo funciona

- **Gancho.** Usa `post_parse_analyze_hook`. Cada sentencia se revisa después de analizarla y antes de planificarla o ejecutarla. Funciona igual con el protocolo simple y con el extendido (consultas preparadas).
- **Analizador.** Usa el del propio servidor (`raw_parser` y `raw_expression_tree_walker`) para obtener los hechos que evalúa `dbshield-core`. No incrusta una segunda copia del analizador de PostgreSQL dentro de PostgreSQL. Sobre las 126 consultas de prueba decide igual que `sql-proxy/policy.py`.
- **Varias sentencias.** Si un mismo texto trae varias sentencias, se revisa entero. Si una es peligrosa, no se ejecuta ninguna, igual que en el proxy.
- **Alcance.** Solo se revisa lo que envía el cliente. El SQL interno de funciones y extensiones no se revisa, porque esas funciones las crea el DBA.

### Por qué un archivo y no `NOTIFY`

Cuando la extensión bloquea una consulta, PostgreSQL aborta la transacción. Un `NOTIFY` o un `INSERT` en una tabla de auditoría se desharían junto con ella, y la alarma no sonaría justo cuando hay un ataque. Por eso la extensión escribe el evento como archivo en `dbshield.events_dir/pending-history/`, con el mismo formato que el agente. El backend lo detecta al instante con `WatchService` y lo envía a la web, a Telegram y a Jira.

## Auditoría, cuarentena y monitoreo de salida

Las tres funciones se activan por tabla. Las ejecuta el superusuario (el DBA) en la base del cliente:

```sql
SELECT dbshield.audit_table('public.clientes', 'id');     -- auditoría de cambios
SELECT dbshield.protect_table('public.clientes', 'id');   -- cuarentena automática
SELECT dbshield.grant_access('usuario_del_backend');      -- deja que DB-Shield lea y gestione
```

### Auditoría (`dbshield.audit_log`)

Un trigger guarda cada `INSERT`, `UPDATE` y `DELETE` con:

- los valores de **antes** y **después** (en `jsonb`);
- el usuario de base de datos, el usuario y la IP que declara la aplicación, y la IP de la conexión;
- la transacción.

La bitácora es **de solo inserción**: `UPDATE`, `DELETE` y `TRUNCATE` sobre ella fallan con 42501, incluso para el dueño de la tabla auditada. El usuario de la aplicación no puede leerla.

A diferencia de los bloqueos, la auditoría sí es parte de la transacción, y es lo correcto: si el cambio se deshace con `ROLLBACK`, no ocurrió.

### Cuarentena automática (`dbshield.quarantine`)

Antes de escribir una fila, un trigger revisa sus valores con `dbshield.suspicious_value()`, que detecta dos cosas:

- **Inyección SQL guardada.** El valor se coloca donde lo pondría una aplicación vulnerable (`WHERE c = '<valor>'` y `WHERE c = <valor>`) y se revisa con las mismas 10 reglas. `x' OR '1'='1` da `TAUTOLOGIA_OR`; `x'; DROP TABLE t; --` da `OPERACION_NO_PERMITIDA`. En cambio `O'Brien; calle 5 -- piso 2` no forma SQL válido, así que no se retiene.
- **XSS.** Marcadores como `<script`, `onerror=` o `javascript:`.

Si un valor es sospechoso, **la fila no se escribe**: queda retenida con sus datos, el motivo, la columna y quién la envió. El DBA decide qué hacer con ella:

- `dbshield.quarantine_restore(id)` escribe la fila tal como llegó (un `INSERT`, o el `UPDATE` original).
- `dbshield.quarantine_purge(id)` la descarta y borra el contenido malicioso.

Las dos acciones quedan auditadas. La restauración usa el parámetro interno `dbshield.restaurando`, que solo puede activar un superusuario, así que la aplicación no puede usarlo para saltarse la cuarentena.

En la web, estas filas aparecen en **Bóveda de Cuarentena** junto con las de la columna-bandera de antes. Restaurar y depurar llaman a estas funciones.

### Monitoreo de salida

Los hooks `ExecutorStart` y `ExecutorEnd` miden la operación, las tablas, las filas y la duración de cada sentencia del cliente:

| Parámetro | Por defecto | Qué hace |
|---|---|---|
| `dbshield.large_read_rows` | `1000` | Un `SELECT` que devuelve al menos esas filas genera la alerta `LECTURA_MASIVA` (posible exfiltración). `0` la desactiva. |
| `dbshield.log_activity` | `off` | Registra todas las sentencias con filas, tiempo y tablas. |

Una lectura masiva no se bloquea, porque ya se ejecutó, pero se avisa al instante por la web, Telegram y Jira como "Actividad sospechosa". Lo mismo ocurre con las consultas detectadas en modo `detect`.

## Configuración

| Parámetro | Por defecto | Quién lo cambia | Qué hace |
|---|---|---|---|
| `dbshield.enabled` | `on` | superusuario | Activa o desactiva la protección |
| `dbshield.mode` | `block` | superusuario | `block` rechaza la consulta; `detect` solo avisa y la registra |
| `dbshield.exempt_superusers` | `on` | superusuario | No revisa a superusuarios (migraciones, pg_dump, el DBA) |
| `dbshield.exempt_roles` | vacío | superusuario | Roles exentos, separados por comas |
| `dbshield.events_dir` | vacío | `postgresql.conf` | Carpeta compartida con el backend; si está vacía, los bloqueos solo van al log del servidor |
| `dbshield.log_allowed` | `off` | superusuario | Registrar también las consultas permitidas |
| `dbshield.usuario_app` | vacío | cualquier sesión | Usuario final que declara la aplicación |
| `dbshield.ip_cliente` | vacío | cualquier sesión | IP real del visitante que declara la aplicación |
| `dbshield.control_url` | vacío | `postgresql.conf` | Panel al que se envían las alertas (`https://db-shield.lat`) |
| `dbshield.agent_key` | vacío | `postgresql.conf` | Clave de esta base (panel → Protección). Solo la ve un superusuario |
| `dbshield.control_ca_file` | vacío | `postgresql.conf` | CA propia del panel (opcional) |

Un usuario de aplicación no puede apagar la extensión: `SET dbshield.enabled = off` le devuelve *permission denied*.

> **Importante:** las aplicaciones deben conectarse con usuarios **sin** superusuario. Un superusuario está exento por defecto y, además, podría desactivar la extensión.

## Avisar a db-shield.lat

Con `dbshield.control_url` y `dbshield.agent_key`, un proceso de fondo de la propia extensión
(`dbshield uplink`, visible en `pg_stat_activity`) envía las alertas por HTTPS saliente cada 2
segundos y un latido cada 10. Si `events_dir` está vacío, usa `<datos>/dbshield_events`. Si el
panel no responde, los eventos se acumulan en disco (hasta 10 000) y salen al volver; la
protección no depende del panel. Cambiar la clave: editar `postgresql.conf` y
`SELECT pg_reload_conf()`.

```sql
SELECT value FROM dbshield.status() WHERE setting = 'uplink';   -- "activo (último envío …)"
```

## Instalación en el servidor del usuario

En el panel: **Protección → Instalar DB-Shield en mi motor**. Muestra la clave y estos pasos:

```bash
curl -fLO https://db-shield.lat/descargas/dbshield-pg16-linux-x86_64.tar.gz   # 15, 16 o 17
sudo tar -xzf dbshield-pg16-linux-x86_64.tar.gz -C /
# postgresql.conf: shared_preload_libraries = 'dbshield', dbshield.control_url, dbshield.agent_key
sudo systemctl restart postgresql
psql -d mibase -c 'CREATE EXTENSION dbshield'
```

## Instalación en un VPS (imagen Docker)

```bash
# Desde dbshield-rs/
docker build -f pg_extension/Dockerfile -t dbshield-postgres:16 .
```

La imagen arranca con `shared_preload_libraries=dbshield` y `dbshield.events_dir=/events`. En la primera inicialización ejecuta `CREATE EXTENSION dbshield`, que agrega estas funciones de ayuda:

```sql
SELECT * FROM dbshield.status();                         -- configuración y estado
SELECT dbshield.inspect('SELECT 1 UNION SELECT 2');      -- qué regla incumple, sin ejecutarla
```

Para un PostgreSQL 16 que ya tienes instalado, sin Docker: compila con `cargo pgrx package`, copia los archivos a `lib/` y `extension/`, agrega `shared_preload_libraries = 'dbshield'` en `postgresql.conf` y reinicia el servidor.

## Probar

```bash
pg_extension/test/integration.sh dbshield-postgres:16
```

La prueba levanta un PostgreSQL temporal y crea un usuario de aplicación sin superusuario. Luego comprueba:

- consultas legítimas y ataques, con el protocolo simple y con el extendido;
- que una cadena con varias sentencias no ejecute nada si una es peligrosa;
- la exención de superusuarios, el modo `detect` y que la aplicación no pueda apagar la extensión;
- los eventos: formato, IP, contexto de la aplicación y que nunca incluyan el SQL;
- la auditoría: antes y después, solo inserción y permisos;
- la cuarentena: detección, que la fila no se escriba, restaurar, depurar y no poder saltársela;
- la lectura masiva.

En total son 58 comprobaciones.

## Límites

- Solo cubre PostgreSQL 16. Para las versiones 15, 17 y 18 hay que compilar con `--features pg15`, `pg17` o `pg18`.
- La imagen usa Debian (glibc), mientras que antes se usaba `postgres:16-alpine`. Si un volumen de datos existente se creó con la imagen Alpine, conviene ejecutar `REINDEX DATABASE` después del cambio, porque el orden de los textos puede variar entre musl y glibc. Un volumen nuevo no tiene este problema.
- El usuario y la IP que declara la aplicación son eso: datos que ella declara. El usuario de base de datos y la IP de la conexión se registran siempre.
