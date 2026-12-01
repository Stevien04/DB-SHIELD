# DB-Shield SDK para Java

Librería que la aplicación del cliente agrega para trabajar con DB-Shield. Hace dos cosas
con cada consulta JDBC, antes de enviarla:

1. **Le pega el contexto**: quién la pidió, desde qué IP y en qué página.
   ```sql
   /* dbshield: usuario='maria@empresa.com', ip='190.45.10.20', ruta='/clientes/buscar' */
   SELECT nombre FROM clientes WHERE id = ?
   ```
   El agente y la extensión de PostgreSQL leen este comentario. Cuando bloquean una
   consulta, la alerta dice el usuario de la aplicación, la IP real y la ruta, no solo
   "usuario de base `app` desde la IP del servidor".
2. **La revisa con el mismo núcleo Rust** (`dbshield-core`, las 10 reglas), dentro del
   proceso y sin pasar por la red. Si incumple una regla, lanza `SqlBlockedException`
   (SQLSTATE `42501`) y la consulta no sale de la aplicación.

**No reemplaza al agente, lo complementa.** El agente sigue revisando todo lo que llega a la
base, incluido lo que no pasa por el SDK. La excepción es **SQLite**: no tiene red, así que
no se le puede poner un agente delante y el SDK es su única protección.

| Motor | Revisión local | Contexto en el agente o la extensión |
|---|---|---|
| PostgreSQL | Sí (libpg_query) | Sí |
| MySQL / MariaDB | Sí (dialecto MySQL) | Sí |
| SQLite | Sí (dialecto SQLite) | No hay agente |
| Otros (H2, SQL Server...) | No, solo se añade el contexto | Según el motor |

## Spring Boot

Se agrega la dependencia y no hace falta código:

```xml
<dependency>
  <groupId>com.dbshield</groupId>
  <artifactId>dbshield-sdk-java</artifactId>
  <version>2.0.0</version>
</dependency>
```

La autoconfiguración:

- envuelve cada `DataSource` (Hikari o el que sea) con `DbShieldDataSource`;
- registra un filtro web justo **después de Spring Security**, que toma de cada petición el
  usuario autenticado, `request.getRemoteAddr()` y la ruta **sin** query string;
- hace que **Flyway migre con el DataSource original**, porque las migraciones crean tablas y
  eso es justo lo que DB-Shield no permite a la aplicación.

```properties
dbshield.sdk.enabled=true          # false: no hace nada
dbshield.sdk.mode=BLOCK            # BLOCK | DETECT (avisa y deja pasar) | OFF (solo contexto)
dbshield.sdk.engine=               # vacío: se detecta con la primera conexión
dbshield.sdk.add-context=true
dbshield.sdk.require-native=false  # true: no arranca si la librería nativa no carga
dbshield.sdk.exclude-beans=        # DataSource que no se envuelven (p. ej. uno de reportes)
dbshield.sdk.filter.enabled=true
```

Para reaccionar a los bloqueos (métricas, auditoría propia) basta declarar un bean
`BlockListener`. El aviso trae la regla, el motor y el contexto, **nunca el SQL**. Sin ese
bean, cada bloqueo se registra en el log con el logger `com.dbshield.sdk`.

**IP real detrás de un balanceador.** El filtro usa `getRemoteAddr()` y no lee
`X-Forwarded-For` por su cuenta, porque cualquier cliente puede falsificar esa cabecera.
Para que llegue la IP real hay que configurar
`server.forward-headers-strategy=native` (o `framework`) y que el balanceador sea el único
que puede llegar a la aplicación.

## Sin Spring

```java
DataSource ds = DbShieldDataSource.wrap(hikari)
        .mode(Mode.BLOCK)            // por defecto
        .engine(Engine.POSTGRESQL)   // opcional
        .listener(q -> metrics.increment(q.rule()))
        .build();

try (var scope = DbShieldContext.open(usuario, ipReal, "/buscar")) {
    // todas las consultas de este hilo llevan el contexto
}
```

`DbShieldContext` funciona por hilo. El trabajo que se pasa a otro hilo (`@Async`,
executors, `CompletableFuture`) se envuelve con `DbShieldContext.wrap(runnable)` para
llevarse el contexto.

Para revisar SQL sin JDBC: `SqlInspector.inspect(sql, Engine.MYSQL).rule()`.

## Seguridad del comentario

Los valores salen de la petición web, así que el SDK los limpia antes de escribirlos.
Ninguno puede cerrar el comentario ni cambiar la consulta:

- quita los caracteres de control;
- cambia `* ? ; \ { }` por `_` (sin `*` no se puede cerrar el comentario ni abrir el
  `/*!` ejecutable de MySQL);
- duplica la comilla simple y corta cada valor a 200 caracteres;
- envía la IP solo si tiene forma de IPv4 o IPv6.

El agente vuelve a validar todo esto del otro lado.

El contexto lo **declara la aplicación**: DB-Shield lo muestra como tal y siempre registra
además el usuario de base de datos y la IP de la conexión, que la aplicación no controla.

## Detalles

- **Sentencias preparadas.** Se revisa la plantilla con `?`. Los valores de los parámetros
  son datos y no pueden cambiar la consulta. Para PostgreSQL el SDK traduce `?`→`$1`,
  `??`→`?` y las secuencias de escape JDBC (`{fn ...}`, `{d ...}`, `{call ...}`) igual que el
  driver, pero solo para revisarla: lo que se envía no cambia.
- **`prepareCall`** se revisa, pero no lleva comentario, porque los drivers solo reconocen
  `{call ...}` al inicio del texto.
- **Caché de sentencias del driver.** Un comentario distinto por usuario hace que la misma
  consulta cuente como texto distinto, y la caché de sentencias preparadas del servidor
  (`prepareThreshold` en pgJDBC, `cachePrepStmts` en Connector/J) se aprovecha menos. Si eso
  pesa, se puede usar `add-context=false` y declarar el contexto por sesión con
  `SET dbshield.usuario_app = ...`.
- **DDL.** `CREATE`, `ALTER`, `DROP`, `PRAGMA` y `ATTACH` quedan bloqueados para la
  aplicación, igual que en el agente. Flyway se excluye solo. Liquibase y
  `spring.jpa.hibernate.ddl-auto=update` necesitan un DataSource aparte, que se deja fuera
  con `exclude-beans`.
- **Librería nativa.** El jar incluye `linux-x86-64/libdbshield_ffi.so` (glibc 2.34 o
  superior). En otra plataforma, o si no carga, el SDK avisa una vez y queda en modo "solo
  contexto": la revisión la hace el agente. `require-native=true` lo convierte en error de
  arranque. Para usar otra copia: `-Ddbshield.native.path=/ruta/libdbshield_ffi.so`.

- **Caché de decisiones.** Una consulta ya vista no se vuelve a analizar: pasa de unos
  11 µs a 0,13 µs. Se guarda solo la decisión, nunca el SQL, y el comentario de contexto
  no cuenta, así que todos los usuarios comparten la entrada. El tamaño se cambia con
  `DBSHIELD_DECISION_CACHE_SIZE` (10000; 0 la desactiva) y los contadores se leen con
  `SqlInspector.cacheStats()`.

## Compilar y probar

```bash
./build-native.sh          # compila el núcleo en Docker → native/libdbshield_ffi.so
mvn package                # pruebas unitarias + SQLite real + jar
./test/integration.sh      # PostgreSQL 16 detrás del agente y MySQL 8 reales
```

Requiere Java 17 o superior. La interfaz nativa es C (`dbshield-rs/ffi`), así que los SDK
de Node.js, Python y PHP pueden usar la misma librería.
