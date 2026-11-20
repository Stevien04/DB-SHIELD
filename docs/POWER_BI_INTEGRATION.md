# Integración DB-Shield → Power BI

Cada usuario analiza en Power BI **solo los datos de sus propias bases**: ataques bloqueados por el proxy,
tendencias diarias, estado de protección, cuarentena y su actividad en la bitácora.

## Arquitectura

```
Power BI Desktop / Service ──HTTPS GET + X-API-Key: dbr_…──▶ Nginx ──▶ Backend /api/v1/reports/*
                                                                         │ autentica la clave (huella SHA-256)
                                                                         │ filtra por propietario
                                                                         ▼
                                    blocked.jsonl del proxy (caché) · sistema.conexiones_bases_datos · audit_logs · cuarentena
```

- **No se expone PostgreSQL** a internet: Power BI solo habla con la API HTTPS.
- **Clave de alcance `REPORTES`** (prefijo `dbr_`), distinta de las claves de consultas (`dbs_`):
  solo lectura de métricas, no ejecuta SQL, no está atada a una conexión, vence en 90 días, se puede revocar.
  Una clave `dbs_` no sirve para reportes ni una `dbr_` para ejecutar SQL (verificado en pruebas).
- Respuestas con `Cache-Control: no-store`. Nunca se devuelven SQL, parámetros, contraseñas ni detalles de la bitácora.
- Caché en memoria de los eventos del proxy: el archivo solo se vuelve a leer si cambia su tamaño o fecha.
- Log por solicitud: `reporte=… usuario=… filas=… ms=…` (telemetría de uso).

## Endpoints (GET, cabecera `X-API-Key`)

| Endpoint | Columnas |
|---|---|
| `/api/v1/reports/bloqueos` | evento_id, fecha_hora, fecha, hora, dia_semana, conexion_id, conexion, regla, categoria, usuario_bd, origen |
| `/api/v1/reports/resumen-diario` | fecha, conexion_id, conexion, regla, categoria, total |
| `/api/v1/reports/conexiones` | conexion_id, conexion, motor, propietario, activa, protegida_por_proxy |
| `/api/v1/reports/cuarentena` | conexion_id, tabla, columna, registro, tipo_amenaza, hash_sha256, en_cuarentena, detectado |
| `/api/v1/reports/actividad` | fecha_hora, fecha, accion |

Categorías de reglas: *Inyección SQL* (TAUTOLOGIA_OR, UNION_NO_PERMITIDO), *Escritura peligrosa*
(ESCRITURA_SIN_FILTRO, ESCRITURA_CATALOGO_NO_PERMITIDA, CREACION_NO_PERMITIDA), *Escalada / sistema*
(FUNCION_PELIGROSA, CAMBIO_SEGURIDAD_NO_PERMITIDO), *Operación no permitida* y *Otros*.

Gestión de claves (requiere sesión JWT del panel): `POST /api/v1/integration/report-keys` `{ "name": "Power BI" }`,
`GET /api/v1/integration/report-keys`, revocar con `DELETE /api/v1/integration/keys/{id}`.

## Uso (usuario final)

1. Panel → **Reportes → Power BI** → *Crear clave de reportes*. Copiar la clave (se muestra una sola vez).
2. *Descargar plantilla Power Query* (`DBShield-PowerBI.pq`, ya trae la URL del servidor).
3. Power BI Desktop → Transformar datos → Nueva consulta → Consulta en blanco → Editor avanzado.
   Pegar cada bloque del archivo con el nombre indicado (parámetros `DBShieldUrl`, `DBShieldClave`,
   función `fnDBShield` y tablas `Bloqueos`, `ResumenDiario`, `Conexiones`, `Actividad`, `Cuarentena`, `Calendario`).
4. Credencial del origen web: **Anónimo** (la clave viaja en la cabecera, por HTTPS).
5. Relaciones y medidas: `frontend/public/powerbi/medidas.dax` (también descargable desde el panel).

Página sugerida del informe: tarjetas *Ataques hoy*, *Últimos 7 días*, *Variación vs semana anterior*,
*% bases protegidas*; línea de `ResumenDiario[total]` por fecha; barras por `categoria`;
matriz `hora × dia_semana` (mapa de calor de horarios de ataque); tabla de orígenes más frecuentes.

> Power BI Desktop solo funciona en Windows. En Linux usar una máquina Windows o una VM.
> Para actualización programada en Power BI Service la plantilla ya usa URL base fija + `RelativePath`.

## Dashboards de Power BI embebidos en DB-Shield

Cada usuario publica su informe en **su propia cuenta de Power BI** y lo ve dentro del panel (**Reportes → botón Power BI → Mis dashboards**, ruta `/reports/powerbi`).
Modelo *embed for your organization* (inserción segura): DB-Shield solo guarda el enlace; Microsoft pide iniciar sesión
dentro del marco y valida que el usuario tenga permiso sobre el informe. No requiere capacidad Power BI Embedded.

1. Power BI Desktop → informe con la plantilla `.pq` → **Inicio → Publicar**.
2. Power BI Service → informe → **Archivo → Insertar informe → Sitio web o portal** → copiar el enlace o el código `<iframe>`.
3. DB-Shield → Reportes → Power BI → **+ Agregar informe** → nombre + enlace.
4. Power BI Service → modelo semántico → **Actualización programada** (Pro: hasta 8 al día). Los datos no son en vivo.

API (sesión JWT): `GET /api/v1/powerbi/dashboards`, `POST` `{ "name", "url" }`, `DELETE /api/v1/powerbi/dashboards/{id}`.
Tabla `sistema.dashboards_power_bi` (migración V9), máximo 20 por usuario, alta y baja registradas en la bitácora.

Validación del enlace (`PowerBiDashboardService.normalizeEmbedUrl`): solo `https://app.powerbi.com` o
`https://app.fabric.microsoft.com`, ruta `/reportEmbed`, `reportId` GUID obligatorio; se reconstruye con
`reportId`, `groupId`, `ctid`, `pageName` y `autoAuth=true` y se descarta todo lo demás. Rechaza **Publicar en la web**
(`/view?r=`), otros dominios, puertos, credenciales en la URL y esquemas distintos de HTTPS.
Quitar un informe de DB-Shield no lo borra de Power BI.

## Seguridad: qué NO hacer

- **No** usar *Publicar en la web*: el informe queda público y sin autenticación.
- **No** conectar Power BI directo a la base interna.
- Antes de compartir un `.pbix`/`.pbit`, borrar el valor del parámetro `DBShieldClave`.

## Archivos

| Archivo | Rol |
|---|---|
| `backend/.../db/migration/V8__claves_reportes_power_bi.sql` | Columna `alcance` + restricción de integridad |
| `backend/.../application/service/ReportService.java` | Datos por usuario, caché de eventos, categorías |
| `backend/.../application/service/IntegrationKeyService.java` | Claves `dbr_` (crear, listar, autenticar) |
| `backend/.../controller/ReportController.java` | Endpoints `/api/v1/reports/*` |
| `frontend/src/pages/PowerBI.tsx` | Página del panel |
| `frontend/src/pages/PowerBIDashboards.tsx` | Mis dashboards: lista, alta y visor embebido |
| `backend/.../db/migration/V9__dashboards_power_bi.sql` | Tabla de informes embebidos por usuario |
| `backend/.../application/service/PowerBiDashboardService.java` | Validación del enlace, límite y auditoría |
| `backend/.../controller/PowerBiDashboardController.java` | Endpoints `/api/v1/powerbi/dashboards` |
| `frontend/public/powerbi/DBShield.pq`, `medidas.dax` | Plantilla Power Query y medidas DAX |
| `backend/src/test/.../ReportServiceTest.java`, `PostgresReportTest.java` | Pruebas unitarias y con PostgreSQL embebido |

## Página "Reportes" (reporte genérico)

Menú **Reportes** (`/reports`): reporte propio de DB-Shield sin Power BI, con los mismos datos filtrados por usuario
(`GET /api/v1/report-panel`, sesión JWT; `ReportPanelService`). Muestra ataques hoy y en 7 días (con variación),
% de bases protegidas por el proxy, registros en cuarentena, ataques por día (14 días), por tipo y por base
(30 días), horario de ataques (hora de Lima) y los últimos 10 bloqueos. El botón **Power BI** (arriba a la derecha)
lleva a `/reports/powerbi`. El panel del administrador que antes se llamaba "Reportes" ahora se llama "Dashboard".
