# Reporte de cambios y verificación de Grafana — DB-Shield

## Cambios aplicados

1. `sql-proxy/metrics.py`: exportador Prometheus de solo lectura (interno, puerto 9102). Los contadores usan etiquetas **fijas** y nunca incluyen consulta SQL, usuario, IP ni nombre de base de datos.
2. `sql-proxy/proxy.py`: instrumentación conectada al análisis real de sentencias SQL y arranque del exportador en el mismo proceso, sin cambiar las decisiones de la política existente.
3. `sql-proxy/Dockerfile`: copia el nuevo módulo de métricas y declara el puerto interno de observabilidad.
4. `monitoring/prometheus/prometheus.yml`: incorpora ambos trabajos de recolección, backend y proxy SQL.
5. `monitoring/grafana/dashboards/dbshield.json`: **20 paneles** organizados, con métricas de proxy, auditoría real, HTTP y JVM.
6. `docker-compose.yml` y `deploy-vps-compose.yml`: se preserva el aislamiento de puertos. El Compose local evita exigir contraseñas de servicios `demo` si no se usa ese perfil.
7. `backend/pom.xml`: se elimina una dependencia MySQL duplicada; se conservan Actuator y Micrometer.
8. `.env.example`, `GRAFANA_INTEGRATION.md` y apartado de observabilidad en el README: configuración y pasos para presentar.
9. `sql-proxy/test_metrics.py`, `sql-proxy/test_telemetry_flow.py`, `monitoring/test_configuration.py`: pruebas añadidas.
10. `monitoring/check_live.py`: diagnóstico reproducible de los servicios ya desplegados.
11. `.env.example`: exige contraseñas privadas no vacías y provee usuario de BD para VPS.
12. `GUIA_SUSTENTACION_GRAFANA.md`: demostración SQL no destructiva, checklist de entrega y límites.

## Validación realizada en este entorno

- [x] 6 pruebas del exportador Python, incluyendo HTTP 200/404, valores y cardinalidad controlada.
- [x] 1 prueba del cableado proxy -> evento -> métricas, con servidor PostgreSQL simulado y política inyectada.
- [x] 4 pruebas estáticas de archivos Maven/XML, YAML de Compose/Prometheus, permisos, secretos y aprovisionamiento/dashboard Grafana; distribución de paneles sin superposiciones.
- [x] 2 pruebas del script de validación en vivo con respuestas simuladas (éxito y error).
- [x] Compilación sintáctica Python (`py_compile` / `compileall`) del proxy y métricas.
- [x] Archivo ZIP original contrastado con la copia editada: no faltaban archivos originales en el ZIP de Grafana utilizado como punto de partida.
- [x] El endpoint de métricas no contiene SQL ni identificadores de usuario en etiquetas.

## No verificado automáticamente (debe comprobarse antes de exposición)

- [ ] `docker compose config --quiet`, construcción y arranque completo de los contenedores (Docker no está instalado en este entorno).
- [ ] Compilación y suite completa de Spring Boot (no se dispone del ejecutable Maven aquí).
- [ ] Pruebas del parser `pglast` con PostgreSQL real y de integración extremo a extremo de la UI/Grafana (servicios no levantados aquí).
- [ ] Conexión a tu servidor VPS; no se ha alterado el despliegue en funcionamiento.

**Para la sustentación:** muestra ambos indicadores `up=1`, envía SQL permitido y bloqueado a una BD de ensayo **por el proxy**, confirma que aumenten los contadores y conserva capturas como evidencia. No presentes los contadores SQL como cobertura de MySQL ni de conexiones directas fuera del proxy.

Resumen: **13 pruebas automáticas superadas** en el entorno de análisis (6 + 1 + 4 + 2). Esta cifra no incluye un arranque real de Docker ni una ejecución de Maven.
