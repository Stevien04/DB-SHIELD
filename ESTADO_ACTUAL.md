# Estado actual de la corrección

Fecha: 11 de noviembre de 2026.

## Correcciones implementadas

1. Se sustituyeron las vistas simuladas de reportes, usuarios y bases de datos. No hay Math.random, historial fijo de consultas, botón de pánico ficticio ni límites de recursos aparentes en frontend/src.
2. Se agregó un endpoint administrativo de telemetría con mediciones del proceso/JVM y temporizadores HTTP. Una medición ausente se muestra como no disponible.
3. Las sesiones Redis usan un único hash por cuenta exacta, con scripts Lua para crear, validar y limpiar vencimientos. El cierre global es un DEL atómico; no existe índice separado que pueda quedar huérfano. Límite de 100 sesiones activas por cuenta.
4. El registro local sincroniza creación y revocación y conserva la distinción entre cuentas como Ana y ana.
5. El cierre de sesión del navegador espera la revocación remota. Ante fallo de red/auditoría conserva la sesión y muestra un error. Una respuesta 401 en rutas protegidas limpia el estado local.
6. Cambiar contraseña/rol o suspender una cuenta revoca sus sesiones.
7. La auditoría tiene bloqueo pesimista de una cabecera en PostgreSQL, hashes de contenido versión 2 con serialización JSON y propagación de fallos. Los errores no se convierten en éxito silencioso.
8. Se agregó verificación paginada de la cadena y protección PostgreSQL contra UPDATE/DELETE ordinarios. Los eventos PRE representan una intención previa a la operación.
9. Se agregaron eventos de login fallido y solicitudes de cierre/revocación de sesiones.
10. El historial del proxy guarda decisiones permitidas y bloqueadas en PostgreSQL mediante una cola persistente con confirmación. Los eventos se identifican por UUID para reintentos idempotentes. La cola admite 10000 pendientes y detiene consultas antes de reenviarlas si se llena.
11. El historial y la bitácora tienen páginas, filtros y controles de acceso; el endpoint anterior de auditoría devuelve como máximo 200 registros para compatibilidad.
12. Se conservó la caché Redis de 30 s y se corrigió el nombre del panel: cuenta cálculos completados, no consultas SQL individuales.
13. Se deshabilitó show-sql y se configuró rotación de logs de contenedor a 3 archivos de 10 MiB por servicio.
14. Se centralizó CORS. La orquestación dependiente de infraestructura se ubicó en infrastructure/service, conservando las reglas ArchUnit.
15. El adaptador JDBC de cuarentena usa el conector central con SSL y credenciales actuales, valida identificadores y confirma transacciones con exactamente un registro modificado. La prueba ejecuta un UPDATE real en H2.
16. Se retiraron los generadores de amenazas del navegador. Los registros en cuarentena se consultan desde el backend y no se presentan bloqueos del proxy como filas aisladas.
17. El frontend usa npm ci en Docker para respetar package-lock.json. La documentación vigente se distingue de los antecedentes.
18. Integración con Telegram (bidireccional): alertas al administrador cuando el proxy bloquea una consulta, cuando hay inyección SQL en el login o una cuenta queda bloqueada por fuerza bruta; comandos `/estado` y `/ayuda` solo para el chat autorizado. Implementada como puerto `SecurityAlertPort` y adaptador `TelegramAlertAdapter` (asíncrono, anti-spam, reintentos, sin exponer el token). Incluye panel web para ADMIN_DBA con envío de prueba, auditoría `TELEGRAM_TEST_PRE`, métrica `dbshield_telegram_alerts_total` y panel en Grafana. Guía: docs/TELEGRAM_INTEGRATION.md.
19. Se recuperó el diseño visual de la versión anterior (encabezados con degradado, tarjetas con íconos, gráficos circulares, barras por tipo de ataque, modales de historial y exportación a PDF, Bóveda de Cuarentena) en Usuarios, Base de Datos, Reportes y Cuarentena, conectado a datos reales. Se agregó `GET /api/v1/admin/security-summary` (ADMIN_DBA) con totales de decisiones del proxy, bloqueos por regla y actividad por conexión. Siguen retirados los valores simulados (Math.random, consultas de ejemplo fijas y botón de pánico ficticio).

20. Features no funcionales completadas (13/11/2026):
    - **Logs**: `logback-spring.xml` con consola, archivo rotativo `logs/dbshield.log` (10 MB por archivo, 14 días, tope 200 MB, comprimidos) y buffer en memoria de 1000 eventos. Cada línea lleva `req=<X-Request-Id>` y `user=<usuario>`. `RequestLoggingFilter` registra método, ruta, estado y duración (nunca cuerpo, query, cabeceras ni tokens) y devuelve `X-Request-Id`.
    - **Caché**: si Redis está deshabilitado se usa Caffeine con el mismo TTL de 30 s (antes no había caché en local). Redis publica estadísticas. `GET /api/v1/admin/observability/cache` muestra aciertos, fallos y tasa de acierto, y `DELETE /api/v1/admin/observability/cache/{nombre}` vacía la caché (queda auditado como `CACHE_EVICT_PRE`).
    - **Telemetría**: `/api/v1/admin/telemetry` añade CPU del sistema, núcleos, memoria no-heap, hilos, GC, latencia máxima, errores 4xx/5xx, eventos de log por nivel y versión de Java.
    - **Logs vía API**: `GET /api/v1/admin/observability/logs?level=&q=&limit=` (solo ADMIN_DBA).
    - **Historial de sesiones**: `GET /api/v1/auth/sessions/history` devuelve los últimos 50 inicios, cierres, revocaciones e intentos fallidos de la propia cuenta.
    - **Frontend**: nueva página **Observabilidad** (ADMIN_DBA) con pestañas Telemetría, Logs y Caché, que se actualiza cada 5 s. «Mis sesiones» ahora incluye el historial de accesos.
    - Prueba `ObservabilityFlowTest` (5 casos): caché con aciertos y vaciado, correlación de logs sin tokens, telemetría, historial propio y permisos por rol.

## Evidencia ejecutada

- 13/11/2026: `mvn test` (JDK 21) → 80 pruebas, 0 fallos, 4 omitidas (Redis/TLS externos). `tsc` y `vite build` del frontend correctos.

- Compilación TypeScript y Vite de producción correcta.
- Suite Java: 75 pruebas descubiertas, 71 correctas, 4 omitidas, sin fallos (JDK 21).
- Integración Telegram: 17 pruebas contra una Bot API simulada en local (formato, anti-spam, reintentos, errores, comandos, flujo HTTP de login y proxy, permisos y métrica).
- Incluye concurrencia de escritores de auditoría, detección de alteración y eliminación de cola, propagación de fallos, flujo HTTP de login/sesiones/logout, restricciones por rol, persistencia idempotente de eventos y actualización JDBC real en H2.
- Monitoring: 21 pruebas descubiertas, 13 correctas y 8 omitidas por dependencias no accesibles en el aislamiento.
- Exportador de métricas del proxy: 6 pruebas correctas.
- Flujo proxy → decisión → cola de historial → HTTP de métricas: 1 prueba correcta con política y upstream simulados.
- Las comprobaciones de sintaxis Python y JSON se ejecutan antes de empaquetar.

Las cuatro pruebas Java omitidas son dos de Redis y dos de TLS/registro externo. No hay un resultado exitoso de Redis/TLS real que pueda atribuirse a esta ejecución.

## Pendiente y límites prácticos

- Google permanece pendiente a solicitud del propietario. El código se conserva, pero no se habilitó ni se autenticó una cuenta externa.
- Despliegue Docker Compose verificado (12/11/2026): migraciones V1–V10 aplicadas en PostgreSQL 16, Redis autenticado, métricas del proxy y del backend recolectadas por Prometheus y Grafana operativo (monitoring/check_live.py sin errores). Se actualizó pglast 7.10 → 7.22 en sql-proxy porque la versión anterior ya no está publicada en PyPI; las pruebas de política y métricas del proxy pasan con la nueva versión.
- La ejecución Python con librerías descargadas fuera del aislamiento no fue autorizada. Las pruebas Lua adicionales se incluyeron para ejecutarlas en un entorno con las dependencias de monitoring/requirements-test.txt; no se presentan como ejecutadas.
- Los tests Java de persistencia usan H2; no sustituyen probar las migraciones V8–V10 en PostgreSQL. El trigger de solo inserción es específico de PostgreSQL.
- La cadena detecta cambios mientras la cabecera y el mecanismo de comprobación sean confiables. Un superusuario puede alterar tablas y deshabilitar triggers. Para garantías forenses superiores se requiere un anclaje externo/WORM con administración separada.
- Los registros antiguos de hash versión 1 no pueden garantizar recomputación exacta del contenido por cambios históricos en precisión de fechas. El verificador distingue registros legados y no devuelve fullyVerified=true cuando existen.
- El historial nuevo comienza al desplegar esta edición; no se inventa ni se recupera actividad anterior inexistente. Los archivos blocked.jsonl antiguos siguen como registros recientes de compatibilidad.
- Las decisiones del protocolo preparado se registran al inspeccionar Parse; no son un contador de todas las ejecuciones posteriores del mismo statement.
- Reto de integración: se eligió la opción de tres herramientas (Grafana/Prometheus, Telegram y Google). Telegram se verificó con una Bot API simulada; el envío real requiere configurar TELEGRAM_BOT_TOKEN y TELEGRAM_CHAT_ID con un bot propio. Google requiere configurar GOOGLE_CLIENT_ID para su demostración.
- La cuarentena exige tabla, clave y bandera configuradas en el modelo de conexión; no se promete un escaneo profundo automático completo desde la interfaz.

## Demostración sugerida

Con Docker activo y secretos propios:
1. Verificar servicios con monitoring/check_live.py.
2. Crear dos sesiones de una cuenta, listar y revocar una. Su JWT debe recibir 401.
3. Consultar el resumen dos veces antes de 30 s y después del TTL.
4. Generar una decisión permitida y una bloqueada por el proxy; revisar historial persistente y métricas.
5. Consultar bitácora, filtrar por usuario/acción y verificar integridad.
6. Mostrar Grafana con targets UP y variaciones correspondientes a las acciones.
7. Configurar Telegram, pulsar «Enviar mensaje de prueba», provocar un bloqueo del proxy y escribir /estado al bot (ver docs/TELEGRAM_INTEGRATION.md).
8. Configurar GOOGLE_CLIENT_ID y demostrar el inicio de sesión con Google.

## Referencias técnicas del cambio

- Scripts Lua atómicos: https://redis.io/docs/latest/develop/programmability/eval-intro/
- Bloqueos JPA: https://docs.spring.io/spring-data/jpa/reference/jpa/locking.html

Estas referencias sustentan el mecanismo; no constituyen evidencia de despliegue de este proyecto.

## 21. Fusión con la rama «integración Jira + Power BI» (13/11/2026)

Esta carpeta (DB-Shield-Final) une DB-Shield-Corregido con el zip si783-2026-ii-...-integracion-jira-powerbi. Se tomó como base la versión corregida (Redis, Telegram, Grafana, auditoría encadenada, sin datos simulados) y se incorporaron los módulos nuevos de la otra rama:

- **Jira Cloud**: JiraIntegrationService, JiraRestAdapter, JiraController (/api/v1/jira/*), puertos IssueTrackerPort, OperationalHealthPort, SecretCipherPort (implementado por ConnectionCredentials) y OperationalHealthAdapter. La cuarentena crea/cierra tickets desde ThreatController. Guía: docs/JIRA_INTEGRATION.md.
- **Power BI y Reportes**: ReportService, ReportPanelService, PowerBiDashboardService, ReportController (/api/v1/reports/*, clave dbr_), ReportPanelController (/api/v1/report-panel), PowerBiDashboardController (/api/v1/powerbi/dashboards), endpoints /api/v1/integration/report-keys. Plantillas en frontend/public/powerbi. Guía: docs/POWER_BI_INTEGRATION.md.
- **Frontend**: páginas Jira, Reportes, Power BI y Mis dashboards; el antiguo «Reportes» del administrador se llama ahora «Dashboard». Se añadieron privacidad.html y terminos.html (Google Sign-In).
- **Migraciones renumeradas** para no chocar con V8–V10 de la versión corregida: V11 claves de reportes, V12 dashboards Power BI, V13 integración Jira, V14 asignación y fallas Jira.
- **Arquitectura**: los servicios nuevos se ubicaron en infrastructure/service porque dependen de DatabaseAccessService; ArchUnit sigue pasando.
- Nginx del VPS: límite de peticiones y solo GET para /api/v1/reports/. docker-compose admite FRONTEND_PORT, BACKEND_PORT y PROXY_HOST_PORT.
- pom.xml: Lombok 1.18.48 declarado como procesador de anotaciones (necesario para compilar con JDK 23 o superior) y embedded-postgres para pruebas.
- No se tomaron de la otra rama: versiones antiguas de páginas con datos simulados (Math.random, botón de pánico), @CrossOrigin("*"), show-sql: true, scripts patch_*.py/ix_*.cjs, DumpDb, HashGen.java ni la base H2 dbshield.mv.db.

Evidencia (13/11/2026, JDK 27 con -Dnet.bytebuddy.experimental=true para Mockito): mvn test → 106 pruebas, 0 fallos, 0 errores, 4 omitidas (Redis/TLS externos). PostgresReportTest aplicó V1–V14 en PostgreSQL embebido. 	sc --noEmit y ite build correctos. No se ejecutó Docker Compose ni las pruebas Python en esta fusión (Docker detenido y sin Python en el equipo); sql-proxy y monitoring no cambiaron respecto a la versión corregida.
- Limpieza: se retiraron AdminPanel.tsx (reexportación sin uso), MockClientDatabaseAdapter y SyslogAuditAdapter (no usados; la bitácora real es ImmutableAuditAdapter, marcado @Primary), VALIDACION_FINAL_FEATURES.md (resumen desactualizado de este archivo) y docs/antecedentes/backup.sql (datos personales y hashes de contraseñas, sin uso). zip_project.py ahora genera DB-Shield-Final.zip.
