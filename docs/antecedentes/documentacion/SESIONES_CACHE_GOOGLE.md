# DB-Shield: sesiones revocables + caché Redis + Google

## Qué quedó implementado

1. **Sesiones**: al iniciar sesión local, crear una cuenta o iniciar con Google, Spring Boot emite un JWT firmado con identificador `jti` aleatorio; registra el identificador en Redis con TTL igual al vencimiento del JWT. Cada solicitud autenticada valida firma, caducidad, usuario activo y existencia de la sesión. Una revocación se aplica al siguiente request.
2. **Caché**: un resumen agregado de auditoría (`totalRecords`, `loginEvents`, `googleLoginEvents` y hora de cálculo) se consulta en PostgreSQL y se guarda 30 segundos en Redis. No se cachean contraseñas ni contenidos de auditoría. Los cambios recientes pueden tardar 30 segundos en verse en ese resumen; los logs completos permanecen en PostgreSQL.
3. **Logs e historiales**: siguen operando los registros de auditoría del backend y los eventos del proxy PostgreSQL. Grafana/Prometheus muestran contadores reales de seguridad, peticiones HTTP y lecturas del resumen.
4. **Google Sign-In**: ya existía; conserva verificación de firma, emisor, destinatario y correo. Se revisó el acceso por origen cruzado y se mantiene un aviso visible cuando no hay `GOOGLE_CLIENT_ID`. No se puede validar un inicio externo real sin autorizar una aplicación OAuth en Google Cloud.

## Configuración

- Docker: Redis se activa con `DBSHIELD_REDIS_ENABLED=true`, requiere `REDIS_PASSWORD`, no publica el puerto 6379. Se añade `spring-boot-starter-cache` y Spring Cache con `RedisCacheManager`/TTL 30 s.
- Java local sin Docker: `DBSHIELD_REDIS_ENABLED=false` utiliza un registro **en memoria de un solo nodo** para revocación, y no habilita caché Redis. Para demostrar distribución, ejecutar **Docker Compose**.
- El JWT dura lo configurado en `jwt.expiration-ms` (actualmente 24 h). Las sesiones más antiguas de la versión anterior no incluyen `jti` y deberán iniciar sesión otra vez después de actualizar.
- En desarrollo con Vite se permiten orígenes específicos (`http://localhost:5173`, entre otros). En VPS, mantener la API detrás del mismo origen HTTPS; si se necesitan dominios adicionales, configurar `DBSHIELD_ALLOWED_ORIGINS` con lista separada por comas, sin `*`.
- La aplicación web utiliza `/api/v1` con el proxy de Nginx; `frontend/.env.production` ya no apunta a una IP pública fija. **Reconstruir el frontend en VPS** si se reemplazan sus fuentes; el Compose VPS usa una carpeta `frontend-live` precompilada.

## Endpoints implementados

Requieren `Authorization: Bearer <token>` (excepto login y Google config):

| Método | Ruta | Función |
| --- | --- | --- |
| `GET` | `/api/v1/auth/sessions` | Lista sesiones activas propias (`id`, `issuedAtEpochMs`, `expiresAtEpochMs`) |
| `POST` | `/api/v1/auth/logout` | Revoca la sesión actual (204) |
| `POST` | `/api/v1/auth/logout-all` | Revoca todas las sesiones propias (204) |
| `DELETE` | `/api/v1/auth/sessions/{id}` | Revoca una sesión propia (204) |
| `GET` | `/api/v1/audit-log/summary` | Resumen cacheado de auditoría, **solo ADMIN_DBA** |

El logout local solicita la revocación al servidor. Si falla la conexión, el frontend limpia el token local pero **no puede garantizar su revocación remota**: comprueba red y repite el cierre de sesiones. Al faltar Redis, las solicitudes autenticadas responden 503 para evitar tratar sesiones desconocidas como válidas. Un JWT revocado devuelve 401.

## Demostración para Base de Datos II

1. Crear `.env` desde `.env.example` y completar `DB_PASSWORD`, `JWT_SECRET`, `REDIS_PASSWORD` y `GRAFANA_ADMIN_PASSWORD` con secretos independientes. Opcional: `GOOGLE_CLIENT_ID` de tu app OAuth autorizada.
2. `docker compose config --quiet`, luego `docker compose up -d --build`; comprobar `docker compose ps`.
3. Ejecutar `python3 monitoring/check_live.py` y las pruebas `python3 -m unittest discover -s monitoring -p 'test_*.py'`.
4. Iniciar sesión con un usuario de prueba, abrir **Mis sesiones**, usar **Actualizar** y **Revocar**. En una segunda ventana iniciar con el mismo usuario y comprobar que aparecen dos identificadores diferentes. Revocar uno y confirmar que sus llamadas a la API devuelven 401.
5. Como ADMIN_DBA, en **Mis sesiones** consultar el resumen de auditoría, actualizar dos veces en menos de 30 segundos y comprobar que `Último cálculo` no cambia. Pasados 30 segundos, la siguiente lectura debe calcular una hora nueva. En Grafana, el panel **Lecturas PostgreSQL para caché de auditoría** incrementa solamente en los fallos de caché.
6. Para probar mediante terminal sin copiar tokens: `python3 monitoring/demo_sessions_cache.py` (solicita usuario y contraseña por consola; al terminar revoca la sesión de la prueba).
7. Para Google, abrir la pantalla login con `GOOGLE_CLIENT_ID` válido, un origen JavaScript autorizado por Google y HTTPS en producción. La integración no funciona con un ID ficticio.

## Advertencias

- El caché es **de un resumen agregado**, no una caché arbitraria de SQL ni de todos los historiales.
- La gestión distribuida depende de Redis y de la disponibilidad de su servidor; no debe usarse `DBSHIELD_REDIS_ENABLED=false` con múltiples réplicas.
- El token continúa guardándose en `localStorage` en esta edición heredada. Aplicar CSP y controles XSS, o migrar a cookies `HttpOnly` + CSRF si se va a ofrecer como servicio público.
- Los cambios de contraseña o de rol no invalidan automáticamente todas las sesiones anteriores. El filtro comprueba el estado actual del usuario y las autoridades se leen desde la BD; se recomienda revocar todas las sesiones tras cambiar credenciales.
- La implementación usa comprobaciones y tests unitarios; la **prueba integral de Docker/Spring Boot/Google** debe hacerse en el equipo o VPS real con credenciales propias.
