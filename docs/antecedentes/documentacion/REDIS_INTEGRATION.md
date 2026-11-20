# Integracion Redis (NoSQL) para DB-Shield

## Objetivo y alcance

Se agrego **Redis** como base NoSQL de clave-valor para **controlar intentos fallidos de login**, sin sustituir PostgreSQL. Redis es una integracion REAL con Spring Boot: el backend reserva cada intento atomicamente mediante un script Lua; el contador tiene TTL y se borra cuando la contrasena es correcta. Grafana/Prometheus continúan operando y ahora incluyen 20 paneles con indicadores de autenticación y lecturas PostgreSQL de la caché.

**En esta edición se añadió caché para resúmenes de auditoría y registro de sesiones JWT revocables en Redis.** El caché expira a los 30 segundos; el registro de sesiones expira con cada token. No se cachean consultas SQL arbitrarias ni historiales completos. La proteccion abarca **POST `/api/v1/auth/login`**; el login social de Google, registro y peticiones API externas no usan este limitador.

## Archivos y responsabilidades

| Ruta | Funcion |
| --- | --- |
| `backend/pom.xml` | dependencia `spring-boot-starter-data-redis`, gestionada por Spring Boot |
| `backend/src/main/resources/application.yml` | propiedades Redis, timeouts y limites por defecto |
| `backend/src/main/java/com/dbshield/infrastructure/security/LoginAttemptLimiter.java` | contrato de limitacion |
| `backend/src/main/java/com/dbshield/infrastructure/security/RedisLoginAttemptLimiter.java` | script Lua atomico y claves hasheadas SHA-256 |
| `backend/src/main/java/com/dbshield/infrastructure/security/DisabledLoginAttemptLimiter.java` | modo local sin Redis |
| `backend/src/main/java/com/dbshield/infrastructure/adapter/in/web/controller/AuthController.java` | login 401, bloqueo 429, servicio indisponible 503 |
| `frontend/src/pages/Login.tsx` | mensajes comprensibles ante 429/503 |
| `docker-compose.yml`, `deploy-vps-compose.yml` | Redis autenticado, volumen persistente y healthcheck |
| `monitoring/grafana/dashboards/dbshield.json` | cuatro paneles para autenticación y caché, total **20** |
| `monitoring/demo_redis.py` | prueba reproducible con una cuenta aleatoria inexistente |
| `monitoring/check_live.py` | comprueba PING autenticado Redis ademas de Grafana/Prometheus |

## Preparacion local (Docker Compose)

1. Copiar el ejemplo de entorno: `cp .env.example .env` (en Windows, crear `.env` copiando el contenido).
2. Rellenar `DB_PASSWORD`, `JWT_SECRET`, `GRAFANA_ADMIN_PASSWORD` y **`REDIS_PASSWORD`** con secretos distintos y fuertes. No subir `.env` al repositorio.
3. Iniciar: `docker compose config --quiet && docker compose up -d --build`.
4. Revisar: `docker compose ps` y `python3 monitoring/check_live.py`.
5. Abrir la app en `http://localhost` y Grafana en `http://localhost:3000` (Grafana publica solo en `127.0.0.1`).

Redis no expone el puerto 6379 al anfitrion ni a Internet: solo es accesible dentro de `dbshield-net`. Usa `requirepass`, almacenamiento AOF y limites de memoria sin eviccion de contadores. El backend **espera a que el healthcheck de Redis sea correcto** antes de arrancar.

### Parametros

| Variable | Valor por defecto en Compose | Descripcion |
| --- | --- | --- |
| `REDIS_PASSWORD` | obligatorio | Clave exclusiva de Redis, no compartir |
| `DBSHIELD_REDIS_MAX_ATTEMPTS` | `5` | Intentos permitidos antes del 429 |
| `DBSHIELD_REDIS_WINDOW_SECONDS` | `600` | Ventana original del contador |
| `DBSHIELD_REDIS_LOCK_SECONDS` | `600` | Duracion del bloqueo tras el ultimo fallo/intentado |

Con 5 intentos incorrectos se reciben 5 respuestas HTTP **401**. El **6.º intento responde 429** con cabecera `Retry-After`. Si un login tiene exito antes del bloqueo se borra el contador. Al alcanzar el quinto intento, el TTL del contador se renueva al tiempo de bloqueo configurado.

La clave Redis tiene formato `dbshield:auth:attempts:<hash SHA-256>` donde el hash corresponde al usuario normalizado + direccion remota. No almacena nombres de usuario ni IP en claro en las claves. Se usa `request.getRemoteAddr()` en vez de confiar directamente en `X-Forwarded-For`: detras de un proxy Nginx, varias personas pueden compartir la misma direccion remota para un mismo nombre de usuario. Es una limitacion conocida; para identificacion individual de IP debe configurarse un proxy de confianza y validarse estrictamente la cadena de encabezados. No existe bloqueo permanente ni borrado de cuentas.

Si Redis no esta disponible, el login ordinario responde **503 (fallo seguro)** en lugar de permitir intentos ilimitados. Reiniciar Redis o recuperarlo permite volver a autenticar. La integracion permanece deshabilitada (`DBSHIELD_REDIS_ENABLED=false`) cuando se ejecuta el backend Java aisladamente sin Docker. Docker Compose activa la proteccion automaticamente.

## Demostracion para la sustentacion

No usar la cuenta de administrador: se genera automaticamente un usuario ficticio que no existe en el sistema. Con los servicios funcionando, ejecutar:

```bash
python3 monitoring/demo_redis.py
```

La salida esperada son 5 respuestas `401` y una `429` (y el header Retry-After). Para inspeccionar Redis **sin imprimir la contraseña**, ejecutar:

```bash
docker compose exec redis sh -c 'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli --scan --pattern "dbshield:auth:attempts:*"'
```

El script de demostracion no crea usuarios ni cambia registros; solo envia credenciales falsas para una identidad generada en cada ejecucion.

En Grafana, abrir el dashboard **DB-Shield | Observabilidad**. Los paneles 17 y 18 muestran intentos fallidos y bloqueos. Para observar tasas, utilizar un periodo de al menos 5 minutos y esperar a que Prometheus recoja nuevas metricas. Estas metricas tienen etiquetas de resultado fijas, no incluyen usuario ni IP.

## Pruebas y despliegue VPS

En un equipo con Java 21, Maven y Docker:

```bash
cd backend && mvn test && cd ..
python3 -m pytest -q monitoring
python3 monitoring/check_live.py
python3 monitoring/demo_redis.py
```

Las pruebas unitarias Java comprueban uso del script atomico, claves SHA-256, TTL, limites, errores, limpieza de contador y respuestas HTTP. Se debe ejecutar `mvn test` en una maquina que disponga de Maven y dependencias; la validacion estatica por si sola no demuestra compatibilidad de runtime.

En VPS usar `docker compose -f deploy-vps-compose.yml config --quiet` y actualizar **el JAR backend** para que contenga las nuevas clases y dependencia Redis. Ese Compose monta `backend-live.jar` y depende de una imagen preconstruida: editar archivos fuente no actualiza el backend del VPS por si solo. Revisar `DEPLOYMENT_VPS.md` y no desplegar sin una copia de seguridad de PostgreSQL. Crear `.env` con `REDIS_PASSWORD` en el VPS y ejecutar el despliegue segun la infraestructura instalada.

## Limitaciones y seguridad

- Redis es usado **como almacen NoSQL efimero de contadores**; PostgreSQL mantiene usuarios/auditorias, Grafana solo visualiza.
- Los contadores son por nombre de usuario + direccion observada por backend. El bloqueo puede causar denegacion temporal de acceso para ese par; revisar cabeceras y redes de confianza antes de un servicio publico.
- El limiter es atomicamente seguro ante peticiones concurrentes, pero si Redis se queda sin memoria el login entra en modo 503, nunca en modo ilimitado.
- No se almacenan contraseñas, JWT completos ni consultas SQL en Redis. Se almacenan identificadores aleatorios de sesión, hashes SHA-256 del usuario, metadatos de caducidad y un resumen numérico de auditoría.
- Las validaciones en produccion requieren probar el despliegue real con Docker y revisar los logs. Un test de configuracion exitoso no equivale a prueba de infraestructura funcionando.

## Sesiones y caché añadidos

Consulta [SESIONES_CACHE_GOOGLE.md](SESIONES_CACHE_GOOGLE.md) para endpoints, revocación, pruebas y demostración del caché. Los JWT emitidos por versiones anteriores (sin `jti`) dejan de ser válidos tras actualizar; los usuarios deben iniciar sesión otra vez.
