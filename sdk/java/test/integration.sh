#!/bin/bash
# Prueba del SDK Java con bases reales: PostgreSQL 16 detrás del agente y MySQL 8.
# Uso: test/integration.sh [imagen-del-agente]   (por defecto dbshield-agent:2.0.0)
# Requiere Docker y Maven. Todo es temporal y se elimina al final.
set -uo pipefail
cd "$(dirname "$0")/.."
AGENT=${1:-dbshield-agent:2.0.0}
P=dbs-sdk-$$
NET=$P-net
WORK=$(mktemp -d)
chmod 777 "$WORK"
cleanup() {
  docker rm -f $P-pg $P-agent $P-mysql >/dev/null 2>&1
  docker network rm $NET >/dev/null 2>&1
  docker run --rm -v "$WORK":/w busybox rm -rf /w/events >/dev/null 2>&1
  rm -rf "$WORK"
}
trap cleanup EXIT
docker network create $NET >/dev/null
mkdir -p "$WORK/events"; chmod 777 "$WORK/events"

docker run -d --name $P-pg --network $NET -e POSTGRES_USER=app -e POSTGRES_PASSWORD=app-pw -e POSTGRES_DB=ventas postgres:16 >/dev/null
docker run -d --name $P-mysql --network $NET -p 127.0.0.1::3306 -e MYSQL_ROOT_PASSWORD=root-pw -e MYSQL_DATABASE=ventas \
  -e MYSQL_USER=app -e MYSQL_PASSWORD=app-pw mysql:8.0 >/dev/null
for _ in $(seq 90); do
  docker exec $P-pg pg_isready -U app -d ventas >/dev/null 2>&1 && \
  docker exec $P-mysql mysql -uroot -proot-pw -e 'SELECT 1' >/dev/null 2>&1 && break; sleep 2
done
docker exec $P-pg psql -q -U app -d ventas -c "CREATE TABLE clientes (id INT PRIMARY KEY, nombre TEXT, datos JSONB);
  INSERT INTO clientes VALUES (1, 'Ana', '{\"vip\": true}'), (2, 'Luis', '{}');"
docker exec $P-mysql mysql -uroot -proot-pw -e "CREATE TABLE ventas.clientes (id INT PRIMARY KEY, nombre VARCHAR(50));
  INSERT INTO ventas.clientes VALUES (1,'Ana'),(2,'Luis');" 2>/dev/null

docker run -d --name $P-agent --network $NET -p 127.0.0.1::5432 -e UPSTREAM_HOST=$P-pg -v "$WORK/events":/events "$AGENT" >/dev/null
sleep 3
PG_PORT=$(docker port $P-agent 5432/tcp | head -1 | sed 's/.*://')
MY_PORT=$(docker port $P-mysql 3306/tcp | head -1 | sed 's/.*://')

mvn -q test -Ddbshield.it.postgres=127.0.0.1:$PG_PORT -Ddbshield.it.mysql=127.0.0.1:$MY_PORT -Dtest='RealDatabasesIT,SqliteTest' \
  -Dsurefire.failIfNoSpecifiedTests=false
RESULT=$?
grep -h "Tests run" target/surefire-reports/com.dbshield.sdk.RealDatabasesIT.txt target/surefire-reports/com.dbshield.sdk.SqliteTest.txt

echo "Evento del agente (contexto enviado por el SDK):"
EV=$(docker run --rm -v "$WORK/events":/e busybox sh -c 'for f in /e/pending-history/*.json; do cat "$f"; echo; done' | grep TAUTOLOGIA_OR)
echo "$EV"
FAILS=0
for want in '"appUser":"atacante@empresa.com"' '"clientIp":"203.0.113.7"' '"appRoute":"/login"'; do
  if [[ "$EV" == *"$want"* ]]; then echo "  OK   $want"; else echo "  FALLA $want"; FAILS=$((FAILS+1)); fi
done
if [[ "$EV" == *"maria@empresa.com"* ]]; then echo "  FALLA el bloqueo local llegó al agente"; FAILS=$((FAILS+1)); else echo "  OK   el bloqueo local no llegó al agente"; fi
[ $RESULT -eq 0 ] && [ $FAILS -eq 0 ] && echo "Todas las pruebas pasaron." || { echo "Hubo fallas."; exit 1; }
