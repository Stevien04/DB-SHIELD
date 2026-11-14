# DB Shield edición corregida

Esta edición corrige sesiones, historiales, caché, logs y telemetría, e integra DB-Shield con Grafana/Prometheus, Telegram y Google. Las pantallas de administración y reportes consumen datos del servidor; se retiraron las estadísticas, amenazas y controles de recursos simulados.

Consulta [ESTADO_ACTUAL.md](ESTADO_ACTUAL.md) para conocer cambios, evidencias de pruebas y límites pendientes.

**Guía de uso y pruebas (qué es, cómo funciona y cómo probar cada módulo y botón):** [docs/GUIA_DE_USO_Y_PRUEBAS.md](docs/GUIA_DE_USO_Y_PRUEBAS.md).

## Ejecutar con Docker

1. Copia `.env.example` como `.env`.
2. Configura `DB_PASSWORD`, `JWT_SECRET`, `REDIS_PASSWORD` y `GRAFANA_ADMIN_PASSWORD` con valores independientes. JWT_SECRET debe tener al menos 32 bytes.
3. Ejecuta:

```bash
docker compose config --quiet
docker compose up -d --build
docker compose ps
python monitoring/check_live.py
```

Aplicación: http://localhost. Grafana: http://localhost:3000, accesible en loopback.

Las migraciones heredadas incluyen cuentas de demostración. Cambia sus credenciales y revisa sus permisos antes de exponer el sistema. Esta edición no modifica las migraciones antiguas ni sus checksums.

## Integraciones con herramientas externas

| Herramienta | Qué hace | Configuración |
|---|---|---|
| **Grafana + Prometheus** | Dashboard de observabilidad con 21 paneles (proxy, backend, login, caché, Telegram). | Incluido en Docker Compose. |
| **Telegram** | Alerta al celular del administrador cuando se bloquea una consulta o se ataca el login; comando `/estado`. | `TELEGRAM_BOT_TOKEN` y `TELEGRAM_CHAT_ID`. Guía: [docs/TELEGRAM_INTEGRATION.md](docs/TELEGRAM_INTEGRATION.md). |
| **Google Sign-In** | Inicio de sesión con cuenta Google. | `GOOGLE_CLIENT_ID`. Guía: `docs/antecedentes/documentacion/GOOGLE_SIGNIN.md`. |
| **Jira Cloud** | Ticket por cada ataque bloqueado, registro en cuarentena o falla operativa; se comenta y cierra al restaurar/depurar. | Cada usuario, desde el menú **Jira** (sitio, correo, token, proyecto). Guía: [docs/JIRA_INTEGRATION.md](docs/JIRA_INTEGRATION.md). |
| **Power BI** | Informes con los datos propios de cada usuario vía API HTTPS con clave de solo lectura `dbr_`; dashboards embebidos. | Menú **Reportes → Power BI**. Guía: [docs/POWER_BI_INTEGRATION.md](docs/POWER_BI_INTEGRATION.md). |

Telegram y Google quedan inactivos mientras no se configuren sus variables; el login local funciona igual. Jira y Power BI no usan variables de entorno: cada usuario los activa desde el panel.

## Pantallas y capacidades

- **Usuarios**: tarjetas de resumen, tabla de inquilinos con rol y bases registradas; crear, editar, suspender (con motivo) y reactivar cuentas; historial de acciones por usuario.
- **Base de Datos**: rendimiento del servidor en vivo (CPU, memoria JVM, latencia), inquilinos con sus bases, consultas inspeccionadas y bloqueadas; acceso a la gestión de conexiones (SSL y edición).
- **Reportes** (todos los usuarios): ataques hoy y en 7 días, % de bases protegidas, cuarentena, ataques por día, tipo, base y hora, últimos bloqueos; botón **Power BI** para claves de reportes, plantilla Power Query y dashboards embebidos.
- **Jira**: configuración y prueba de la integración con Jira Cloud.
- **Dashboard** (ADMIN_DBA, antes «Reportes»): gráficos de consultas seguras y ataques interceptados, CPU y memoria; barras por tipo de ataque; buscador de actividad con historial por base y exportación a PDF; bitácora paginada con verificación de integridad.
- **Mis sesiones**: listado, revocación individual, cierre global, historial de accesos (inicios, cierres, revocaciones e intentos fallidos) y resumen de auditoría cacheado.
- **Proxy**: estado real de protección por conexión. El acceso directo a una base puede omitir el proxy.
- **Observabilidad** (ADMIN_DBA): telemetría del backend (CPU, memoria, hilos, GC, latencia, errores), visor de logs filtrable por nivel, texto o ID de petición, y estado de la caché con aciertos, fallos y botón para vaciarla. Los logs completos quedan en `logs/dbshield.log` con rotación.
- **Telegram** (ADMIN_DBA): estado de la integración, contadores de alertas y botón para enviar un mensaje de prueba.
- **Cuarentena** (Bóveda de Cuarentena): bloqueos reales del proxy por base y registros en cuarentena; consulta al backend y operaciones DBA sobre registros marcados; depende de configurar tabla/columnas de cuarentena. No incluye detección profunda automática desde una simulación.

## Arquitectura y persistencia

El dominio permanece separado de Spring, JDBC y JPA. Los contratos están en `application/port`; la orquestación que conoce Spring y persistencia está en `infrastructure/service`. Las reglas ArchUnit se conservaron y pasan.

PostgreSQL conserva usuarios, auditorías y decisiones de inspección. Redis conserva sesiones y el resumen cacheado durante 30 segundos. El proxy escribe una cola de archivos; el backend confirma cada inserción antes de eliminar el archivo correspondiente. Prometheus recoge métricas del backend y del proxy; Grafana tiene 21 paneles. Las alertas de seguridad salen por el puerto `SecurityAlertPort`; el adaptador de Telegram las envía de forma asíncrona, con anti-spam y reintentos.

No se almacenan consultas SQL, parámetros ni contraseñas en el historial del proxy. Una decisión permitida es una autorización de la política, no una confirmación de ejecución SQL exitosa.

## Pruebas

Requisitos: Java 21 y Maven para backend; Node 20 o superior y npm para frontend; Python 3.12 para monitorización/proxy.

Con un JDK más nuevo que 21 (p. ej. 25 o 27), Mockito necesita: `mvn clean test "-DargLine=-Dnet.bytebuddy.experimental=true -XX:+EnableDynamicAgentLoading"`.

```bash
cd backend
mvn clean test
cd ../frontend
npm ci
npm run build
cd ..
python -m pip install -r monitoring/requirements-test.txt
python -m unittest discover -s monitoring -p "test_*.py"
python -m unittest discover -s sql-proxy -p test_metrics.py
python -m unittest discover -s sql-proxy -p test_telemetry_flow.py
```

Para probar la política SQL real, instala también `sql-proxy/requirements.txt` y ejecuta `test_policy.py`. Los scripts `test_integration.py` y `test_external_routes.py` requieren fixtures de PostgreSQL/TLS expresamente configurados; no se ejecutan contra bases del propietario.

## Actualizar una instalación existente

Haz un respaldo de PostgreSQL antes de actualizar. Las migraciones V8–V10 agregan cabecera de cadena, versión de hash, historial del proxy y protección contra UPDATE/DELETE ordinarios en audit_logs. Los propietarios/superusuarios de base de datos aún pueden deshabilitar esos controles; no se promete inmutabilidad absoluta.

La edición cambia las sesiones Redis al espacio `dbshield:session:v2:`. Todas las sesiones anteriores deberán iniciar sesión nuevamente. Cambiar contraseña, rol o estado de cuenta revoca sus sesiones.

El Compose VPS usa `backend-live.jar` y `frontend-live`: reconstruye ambos artefactos antes de desplegar. El ZIP no actualiza automáticamente el servidor ni modifica servicios existentes.

Los informes Word y documentación anterior están preservados en `docs/antecedentes`. Describen etapas previas y no deben emplearse como constancia del estado actual.
