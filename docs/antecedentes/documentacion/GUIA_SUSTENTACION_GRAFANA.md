# Guía de demostración — Integración Grafana en DB-Shield

## Objetivo

Mostrar que **Grafana** visualiza métricas reales obtenidas por **Prometheus** desde Spring Boot y el proxy PostgreSQL de DB-Shield. No es una maqueta y los contadores de SQL no representan tráfico que eluda el proxy.

## Antes de la exposición (equipo con Docker y Docker Compose v2)

1. Copia `.env.example` a `.env`; establece `DB_PASSWORD`, `JWT_SECRET` y `GRAFANA_ADMIN_PASSWORD` con valores únicos fuertes (por ejemplo, generados mediante `openssl rand -hex 32`). No proyectes ni compartas `.env`.
2. Ejecuta `docker compose config --quiet`. Si no muestra errores, ejecuta `docker compose up -d --build`.
3. Consulta `docker compose ps -a`. `proxy-events-init` debe finalizar en estado `Exited (0)` y los servicios principales deben estar en ejecución.
4. Ejecuta `python3 monitoring/check_live.py` cuando los contenedores hayan completado el arranque. Deben aparecer siete verificaciones `[OK]`.
5. Abre `http://localhost:3000` **en el mismo equipo del Docker**. Inicia sesión en Grafana y selecciona `Dashboards > DB-Shield > DB-Shield | Observabilidad`.

## Demostración segura de SQL permitido y bloqueado

Los comandos usan el servicio PostgreSQL interno **a través de `sql-proxy`** y no alteran tablas:

```bash
# Debe completarse: consulta permitida por la política

docker compose exec -T internal-db sh -c 'PGPASSWORD="$POSTGRES_PASSWORD" psql -h sql-proxy -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT 1"'

# Debe ser BLOQUEADA por la política (función pg_sleep): mensaje de error esperado

docker compose exec -T internal-db sh -c 'PGPASSWORD="$POSTGRES_PASSWORD" psql -h sql-proxy -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT pg_sleep(1)"'
```

Comprueba la subida de los indicadores **Consultas permitidas** y **Consultas bloqueadas**. Las gráficas de tasas requieren varias muestras de Prometheus (intervalo de recolección de 15 segundos).

## Qué explicar al docente

- Spring Boot Actuator y Micrometer exponen métricas JVM, HTTP y registros de auditoría realmente persistidos.
- El proxy SQL expone contadores de sentencias inspeccionadas y bloqueos **sin exportar consultas ni identificadores**.
- Prometheus recopila las métricas por red interna y Grafana las visualiza en **20 paneles**.
- Hay pruebas unitarias y un script de diagnóstico: `monitoring/check_live.py`.
- Los contadores SQL son exclusivos del proxy PostgreSQL; **no** cubren MySQL ni accesos directos a PostgreSQL.

## Advertencias que evitan fallos en la presentación

- No puede garantizarse el arranque de Docker en todos los equipos solo mediante pruebas estáticas. **Realiza el arranque completo previamente en el equipo de la exposición.**
- El acceso local de Grafana está limitado a `127.0.0.1:3000`. Si presentas desde un servidor VPS, usa un túnel SSH; no abras Grafana ni los endpoints de Prometheus a Internet.
- En VPS debes sustituir `backend-live.jar` por el JAR recompilado y reconstruir la imagen del proxy; solo cambiar los YAML no activa las nuevas métricas.
- El administrador de demostración incluido en el proyecto original tiene una contraseña conocida: cámbiala antes de publicar DB-Shield.
- No borres los volúmenes de PostgreSQL para solucionar fallos; primero inspecciona los logs y realiza respaldo.

Para solucionar problemas consulta `GRAFANA_INTEGRATION.md` y `VERIFICACION_GRAFANA.md`.

## Demostración adicional: Redis

La edición con Redis dispone de 20 paneles en Grafana. Para demostrar la
limitación de intentos con un usuario de prueba aleatorio (sin afectar usuarios
reales), ejecutar `python3 monitoring/demo_redis.py` y mostrar que después
de 5 respuestas 401 aparece una respuesta 429. Consultar `REDIS_INTEGRATION.md`.
