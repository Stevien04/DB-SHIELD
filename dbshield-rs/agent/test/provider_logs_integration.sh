#!/bin/bash
# Prueba de la detección por logs del proveedor con bases reales:
# PostgreSQL 16 + pgAudit y MySQL 8 con general_log, cada uno con el agente delante.
# Se hacen consultas por el agente (lo normal) y directo a la base (el desvío) y se envían
# los logs al agente por su entrada interna. Uso: provider_logs_integration.sh [imagen]
set -uo pipefail
AGENT=${1:-dbshield-agent:2.0.0}
P=dbs-logs-$$
NET=$P-net
WORK=$(mktemp -d)
chmod 777 "$WORK"
FAILS=0
cleanup() {
  docker rm -f $P-pg $P-mysql $P-agent $P-agent-my >/dev/null 2>&1
  docker network rm $NET >/dev/null 2>&1
  docker run --rm -v "$WORK":/w busybox rm -rf /w/events /w/events-my >/dev/null 2>&1
  rm -rf "$WORK"
}
trap cleanup EXIT
check() { if [[ "$2" == *"$3"* ]]; then echo "  OK   $1"; else echo "  FALLA $1 -> $2"; FAILS=$((FAILS+1)); fi; }
absent() { if [[ "$2" != *"$3"* ]]; then echo "  OK   $1"; else echo "  FALLA $1 -> $2"; FAILS=$((FAILS+1)); fi; }
docker network create --subnet 172.31.77.0/24 $NET >/dev/null
mkdir -p "$WORK/events" "$WORK/events-my"; chmod 777 "$WORK/events" "$WORK/events-my"

# PostgreSQL 16 con pgAudit (imagen de prueba) y logs al estilo RDS.
docker build -q -t dbshield-test-pgaudit:16 - >/dev/null <<'DOCKER'
FROM postgres:16
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends postgresql-16-pgaudit >/dev/null && rm -rf /var/lib/apt/lists/*
DOCKER
docker run -d --name $P-pg --network $NET --ip 172.31.77.10 -e POSTGRES_USER=app -e POSTGRES_PASSWORD=app-pw -e POSTGRES_DB=ventas \
  dbshield-test-pgaudit:16 -c shared_preload_libraries=pgaudit -c pgaudit.log=read,write,function,ddl \
  -c log_connections=on -c "log_line_prefix=%m:%r:%u@%d:[%p]:" >/dev/null
docker run -d --name $P-mysql --network $NET --ip 172.31.77.11 -e MYSQL_ROOT_PASSWORD=root-pw -e MYSQL_DATABASE=ventas \
  -e MYSQL_USER=app -e MYSQL_PASSWORD=app-pw mysql:8.0 --general-log=1 --general-log-file=/var/lib/mysql/general.log >/dev/null
for _ in $(seq 90); do
  docker exec $P-pg pg_isready -U app -d ventas -h 127.0.0.1 >/dev/null 2>&1 && \
  docker exec $P-mysql mysql -uroot -proot-pw -e 'SELECT 1' >/dev/null 2>&1 && break; sleep 2
done
docker exec $P-pg psql -q -U app -d ventas -c "CREATE TABLE clientes (id INT PRIMARY KEY, nombre TEXT); INSERT INTO clientes VALUES (1,'Ana'),(2,'Luis');"
docker exec $P-mysql mysql -uroot -proot-pw -e "CREATE TABLE ventas.clientes (id INT PRIMARY KEY, nombre VARCHAR(50)); INSERT INTO ventas.clientes VALUES (1,'Ana'),(2,'Luis');" 2>/dev/null

# Agentes: 172.31.77.20 (PostgreSQL) y .21 (MySQL) son las IPs de DB-Shield.
docker run -d --name $P-agent --network $NET --ip 172.31.77.20 -e UPSTREAM_HOST=172.31.77.10 \
  -e AGENT_EGRESS_IPS=172.31.77.20 -v "$WORK/events":/events "$AGENT" >/dev/null
docker run -d --name $P-agent-my --network $NET --ip 172.31.77.21 -e UPSTREAM_HOST=nadie -e MYSQL_UPSTREAM_HOST=172.31.77.11 \
  -e AGENT_EGRESS_IPS=172.31.77.21 -v "$WORK/events-my":/events "$AGENT" >/dev/null
sleep 3

pg() { docker run --rm --network $NET --ip "$1" -e PGPASSWORD=app-pw postgres:16 psql -h "$2" -U app -d ventas -tAc "$3" 2>&1; }
my() { docker run --rm --network $NET --ip "$1" mysql:8.0 mysql -h "$2" -uapp -papp-pw --get-server-public-key --ssl-mode=DISABLED ventas -N -e "$3" 2>&1 | grep -v 'Using a password'; }

echo "Tráfico normal (por el agente) y desvío (directo a la base desde 172.31.77.66):"
check "PG por el agente: legítima" "$(pg 172.31.77.30 172.31.77.20 'SELECT nombre FROM clientes WHERE id = 1')" "Ana"
check "PG por el agente: ataque bloqueado" "$(pg 172.31.77.30 172.31.77.20 'SELECT * FROM clientes WHERE id = 0 OR 1=1')" "TAUTOLOGIA_OR"
check "PG directo: el ataque SÍ se ejecuta" "$(pg 172.31.77.66 172.31.77.10 "SELECT count(*) FROM clientes WHERE nombre = '' OR 'a'='a'")" "2"
pg 172.31.77.66 172.31.77.10 "SELECT pg_sleep(0.1)" >/dev/null
check "MySQL por el agente: ataque bloqueado" "$(my 172.31.77.31 172.31.77.21 'SELECT * FROM clientes WHERE id = 0 OR 1=1')" "TAUTOLOGIA_OR"
check "MySQL directo: el ataque SÍ se ejecuta" "$(my 172.31.77.66 172.31.77.11 'SELECT COUNT(*) FROM clientes WHERE id = 0 || 1=1')" "2"
my 172.31.77.66 172.31.77.11 'SELECT nombre FROM clientes UNION SELECT user FROM mysql.user' >/dev/null
sleep 1

docker logs $P-pg > "$WORK/pg.log" 2>&1
# El arranque de la imagen carga las zonas horarias (más de 8 MiB de log); un reenviador real
# manda lotes, así que se envía desde la creación de la tabla de prueba.
docker exec $P-mysql sh -c 'sed -n "/CREATE TABLE ventas.clientes/,\$p" /var/lib/mysql/general.log' > "$WORK/mysql.log"
TOKEN=$(docker run --rm -v "$WORK/events":/e busybox cat /e/provider-logs.token)
TOKEN_MY=$(docker run --rm -v "$WORK/events-my":/e busybox cat /e/provider-logs.token)
post() { docker run --rm --network $NET -v "$WORK":/w curlimages/curl -s -X POST -H "Authorization: Bearer $1" \
  --data-binary "@/w/$2" "http://$3:9103/provider-logs?connection=$4&engine=$5&format=$6"; }

echo "Logs de PostgreSQL + pgAudit:"
R=$(post "$TOKEN" pg.log 172.31.77.20 7 postgresql postgres); echo "    $R"
check "detecta la tautología ejecutada directo" "$R" "TAUTOLOGIA_OR"
check "detecta pg_sleep ejecutado directo" "$R" "FUNCION_PELIGROSA"
check "detecta la conexión directa" "$R" "CONEXION_DIRECTA"
EV=$(docker run --rm -v "$WORK/events":/e busybox sh -c 'for f in /e/pending-history/*.json; do cat "$f"; echo; done' | grep provider-log)
check "evento con el origen del desvío" "$EV" '"origin":"172.31.77.66"'
check "evento como detección (no bloqueo)" "$EV" '"decision":"allowed"'
check "evento con source provider-log y conexión" "$EV" '"connectionId":7'
absent "lo bloqueado por el agente no aparece en los logs" "$(echo "$EV" | grep TAUTOLOGIA | grep -v 172.31.77.66)" "TAUTOLOGIA"
absent "el agente no cuenta como conexión directa" "$EV" '"origin":"172.31.77.20"'
absent "sin SQL en los eventos" "$EV" "clientes"

echo "Mismo log envuelto como CloudWatch (logEvents):"
python3 - "$WORK" <<'PY'
import json, sys
w = sys.argv[1]
lines = open(w + '/pg.log').read().splitlines()
json.dump({"messageType": "DATA_MESSAGE", "logEvents": [{"id": str(i), "timestamp": i, "message": l} for i, l in enumerate(lines)]},
          open(w + '/cloudwatch.json', 'w'))
PY
check "CloudWatch: misma detección" "$(post "$TOKEN" cloudwatch.json 172.31.77.20 7 postgresql postgres)" "TAUTOLOGIA_OR"

echo "Log general de MySQL 8:"
R=$(post "$TOKEN_MY" mysql.log 172.31.77.21 8 mysql mysql-general); echo "    $R"
check "detecta || 1=1 ejecutado directo" "$R" "TAUTOLOGIA_OR"
check "detecta UNION ejecutado directo" "$R" "UNION_NO_PERMITIDO"
check "detecta la conexión directa" "$R" "CONEXION_DIRECTA"

echo "Seguridad de la entrada:"
check "token incorrecto rechazado" "$(post malo pg.log 172.31.77.20 7 postgresql postgres)" "token inválido"
check "token de otro agente rechazado" "$(post "$TOKEN_MY" pg.log 172.31.77.20 7 postgresql postgres)" "token inválido"
check "el log no queda en disco" "$(docker run --rm -v "$WORK/events":/e busybox sh -c 'grep -rl "OR .a.=.a." /e || echo limpio')" "limpio"

echo "Modo línea de comandos (--scan-log):"
docker run --rm -v "$WORK":/w:ro -e AGENT_EGRESS_IPS=172.31.77.20 "$AGENT" dbshield-agent --scan-log /w/pg.log > "$WORK/cli.json"
check "--scan-log encuentra lo mismo" "$(cat "$WORK/cli.json")" "TAUTOLOGIA_OR"

echo
if [ $FAILS -eq 0 ]; then echo "Todas las pruebas pasaron."; else echo "$FAILS pruebas fallaron."; fi
exit $FAILS
