# DB-Shield: integración Grafana + Prometheus (versión revisada)

## ¿Qué monitorea realmente?

- **Spring Boot**: disponibilidad, tráfico y latencia HTTP, errores 5xx, consumo de CPU, memoria JVM e hilos.
- **Auditoría**: `dbshield_audit_records` consulta el número de filas reales persistidas en `audit_logs` (no son datos de demostración).
- **Proxy PostgreSQL**: consultas inspeccionadas, aceptadas por la política y bloqueadas, regla de bloqueo, clientes conectados y rutas externas activas. El nuevo `sql-proxy/metrics.py` exporta los contadores en `GET /metrics` dentro de la red Docker.
- **Prometheus** recoge los dos endpoints cada 15 segundos. **Grafana** aprovisiona automáticamente un dashboard de 20 paneles.

Importante: los contadores SQL **solo cubren conexiones que pasan por el proxy PostgreSQL**; ni MySQL ni conexiones PostgreSQL directas quedan incluidas. Una consulta `allowed` se envió al servidor, pero no significa necesariamente que terminó con éxito. Los contadores del proxy empiezan en cero tras reiniciar el proceso (Prometheus interpreta los reinicios en sus tasas).

## Instalación local

1. Instala Docker Engine y Docker Compose v2.
2. Copia `.env.example` a `.env` en la raíz, y **completa** `DB_PASSWORD`, `JWT_SECRET` y `GRAFANA_ADMIN_PASSWORD` (vacíos por diseño) con valores largos, únicos y privados. Puedes generar cada uno con `openssl rand -hex 32`. Mantén `DB_USER=dbshield_user` para una instalación nueva. Nunca publiques `.env` ni las contraseñas.
3. Si usas Google Sign-In, configura `GOOGLE_CLIENT_ID`. El perfil opcional `--profile demo` requiere además `DEMO_DB_PASSWORD` y `DEMO_ROOT_PASSWORD`.
4. Ejecuta en la raíz:

```bash
docker compose config --quiet
docker compose up -d --build
docker compose ps
docker compose logs --tail=100 backend sql-proxy prometheus grafana
```

5. En la misma máquina donde corre Docker abre **http://localhost:3000**. Inicia sesión con las credenciales definidas en `.env` y navega a **Dashboards > DB-Shield > DB-Shield | Observabilidad**.

Los puertos de Prometheus `9090`, Actuator `9091` y exportador del proxy `9102` **no están publicados al host**. Grafana se expone solo en `127.0.0.1:3000`. **No abras estos puertos a Internet.**

### Compatibilidad del volumen compartido

El proxy corre como usuario sin privilegios (UID `65532`) mientras que el backend
puede inicializar el volumen de eventos como `root`. Ambas variantes de Compose
incluyen `proxy-events-init`, un contenedor de una sola ejecución que ajusta los
permisos del volumen **antes** de iniciar backend y proxy. Debe terminar con
código `0`. Para comprobarlo:

```bash
docker compose ps -a proxy-events-init
docker compose logs proxy-events-init
```

## Verificaciones de aceptación

```bash
# Exportador SQL real (dentro de sql-proxy, que tiene Python instalado)
docker compose exec sql-proxy python -c "import urllib.request; print(urllib.request.urlopen('http://127.0.0.1:9102/metrics').read().decode())"

# Métricas del backend desde la misma red Docker
docker compose exec sql-proxy python -c "import urllib.request; print([s for s in urllib.request.urlopen('http://backend:9091/actuator/prometheus').read().decode().splitlines() if s.startswith('dbshield_audit_records')])"
```

Comprobación integrada de los cuatro servicios, sin dependencias Python externas:

```bash
python3 monitoring/check_live.py
# En VPS:
python3 monitoring/check_live.py --compose deploy-vps-compose.yml
```

En el dashboard, `up{job="dbshield-backend"}` y `up{job="dbshield-sql-proxy"}` deben mostrar **1**. Para demostrar detección, desde el directorio del proyecto ejecuta estas consultas
**no destructivas**, utilizando el proxy SQL interno (el segundo comando debe
devolver un error de bloqueo y puede terminar con código `1`):

```bash
docker compose exec -T internal-db sh -c 'PGPASSWORD="$POSTGRES_PASSWORD" psql -h sql-proxy -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT 1"'
docker compose exec -T internal-db sh -c 'PGPASSWORD="$POSTGRES_PASSWORD" psql -h sql-proxy -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT pg_sleep(1)"'
```

Usa una **base de laboratorio autorizada**; no dependas de consultas destructivas para la demostración. Así se actualizan los contadores de forma real. No ejecutes pruebas destructivas directamente contra producción: una conexión que evite el proxy **no está protegida por él**.

Los paneles de tasas (`rate`, `increase`) requieren al menos dos scrapes para mostrar cambios; inicialmente pueden estar vacíos o marcar 0. Las estadísticas no son simuladas.

## Despliegue VPS

`deploy-vps-compose.yml` usa imágenes preconstruidas y requiere también `DB_USER` en `.env`. Si tu VPS ya tiene PostgreSQL y datos persistidos, **no cambies la pareja usuario/contraseña de la base sin coordinarlo con la base existente**. Crea un respaldo verificable antes de aplicar la actualización.

Antes de desplegar allí debes **reconstruir** la imagen del backend (JAR con Actuator y Micrometer) **y** la imagen `dbshield-sql-proxy:20261003` (incluyendo `metrics.py`). **Importante:** este Compose monta `./backend-live.jar` encima de `/app/app.jar`. Debes actualizar **también el archivo `backend-live.jar` del VPS** con el nuevo JAR; reconstruir solamente la imagen no basta. Asimismo comprueba que los archivos `./nginx.conf`, `./frontend-live` y `/opt/dbshield/tls` ya existen en tu servidor; no se crean con este ZIP. Copiar únicamente el nuevo YAML sobre imágenes antiguas NO es suficiente. Conserva los volúmenes y realiza copia de seguridad de PostgreSQL.

```bash
# En el VPS y en el directorio con .env e imágenes previamente actualizadas:
docker compose -f deploy-vps-compose.yml config --quiet
docker compose -f deploy-vps-compose.yml up -d

# En TU computadora: túnel SSH a la interfaz privada de Grafana
ssh -N -L 3000:127.0.0.1:3000 usuario@tu-servidor
# Luego visita http://localhost:3000
```

El nombre de la imagen de proxy en VPS es el mismo que el anterior para respetar la configuración existente. Debes comprobar que la imagen local bajo ese tag realmente contiene el nuevo `metrics.py`.

## Diagnóstico

| Síntoma | Qué revisar |
|---|---|
| Backend `up=0` | `docker compose logs backend`; imagen con Actuator/Micrometer y base accesible |
| Proxy `up=0` | `docker compose logs sql-proxy`; imagen reconstruida, endpoint `sql-proxy:9102` |
| Dashboard vacío | `docker compose logs grafana`; rutas de provisioning y datasource Prometheus |
| Sin bloqueos | Verifica que el cliente SQL utilice el puerto del proxy, no el de PostgreSQL directo |
| Auditoría sin datos | Comprueba la tabla `audit_logs` y los registros del backend |
| No abre Grafana en una PC remota | Puerto solo local; utiliza SSH tunnel o acceso privado con autenticación |

## Pruebas unitarias incluidas

```bash
cd sql-proxy
python -m unittest -v test_metrics.py test_telemetry_flow.py
cd ..
python -m unittest -v monitoring/test_configuration.py
```

La segunda prueba valida archivos YAML si está instalado `PyYAML` (`pip install pyyaml`). La prueba `test_telemetry_flow.py` usa un PostgreSQL simulado y una política ficticia únicamente para verificar el cableado de métricas; no demuestra el funcionamiento de la detección SQL real. Estas pruebas **no sustituyen** una construcción Maven, Docker Compose y comprobación funcional de Grafana en la infraestructura real.

## Redis y métricas de autenticación

La nueva integración Redis añade dos paneles de autenticación al dashboard
(20 paneles en total). Consulta [REDIS_INTEGRATION.md](REDIS_INTEGRATION.md)
para configurar el control de intentos de acceso y las pruebas de bloqueo.
