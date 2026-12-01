#!/bin/bash
# Prueba de extremo a extremo del agente en la nube del cliente:
# - "DB-Shield": backend real (jar) con PostgreSQL y migraciones Flyway, servido por HTTPS
#   con una CA propia, en su propia red.
# - "Nube del cliente": PostgreSQL con TLS, el agente y una aplicación, en otra red. El
#   backend NO tiene acceso a esa red; el agente solo sale hacia el backend.
# Uso: test/e2e.sh [jar del backend] [imagen del agente]
set -uo pipefail
cd "$(dirname "$0")"
ROOT=$(cd ../../.. && pwd)
JAR=${1:-$ROOT/backend/target/backend-0.0.1-SNAPSHOT.jar}
AGENT=${2:-dbshield-agent:2.0.0}
P=dbs-e2e-$$
CTRL=$P-control
CUST=$P-customer
WORK=$(mktemp -d)
chmod 777 "$WORK"
FAILS=0
cleanup() {
  docker rm -f $P-bkdb $P-backend $P-db $P-agent $P-agent-bad >/dev/null 2>&1
  docker network rm $CTRL $CUST >/dev/null 2>&1
  docker run --rm -v "$WORK":/w busybox rm -rf /w/certs >/dev/null 2>&1
  rm -rf "$WORK"
}
trap cleanup EXIT
check() { if [[ "$2" == *"$3"* ]]; then echo "  OK   $1"; else echo "  FALLA $1 -> $2"; FAILS=$((FAILS+1)); fi; }
docker network create $CTRL >/dev/null
docker network create $CUST >/dev/null

echo "Certificados (CA de DB-Shield y CA del proveedor de la base del cliente)..."
mkdir -p "$WORK/certs"; cp "$JAR" "$WORK/backend.jar"
docker run --rm -v "$WORK/certs":/c -w /c rust:1.91-bookworm bash -c '
  openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=dbshield-ca" -keyout ca-key.pem -out ca.pem 2>/dev/null
  openssl req -newkey rsa:2048 -nodes -subj "/CN=dbshield-control" -keyout control.key -out control.csr 2>/dev/null
  printf "subjectAltName=DNS:dbshield-control\n" > c.cnf
  openssl x509 -req -in control.csr -CA ca.pem -CAkey ca-key.pem -CAcreateserial -days 2 -extfile c.cnf -out control.crt 2>/dev/null
  openssl pkcs12 -export -in control.crt -inkey control.key -out control.p12 -passout pass:changeit -name control
  openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=otra-ca" -keyout other-key.pem -out other-ca.pem 2>/dev/null
  openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=rds-ca" -keyout rds-key.pem -out rds-ca.pem 2>/dev/null
  openssl req -newkey rsa:2048 -nodes -subj "/CN=customer-db" -keyout db.key -out db.csr 2>/dev/null
  printf "subjectAltName=DNS:customer-db\n" > d.cnf
  openssl x509 -req -in db.csr -CA rds-ca.pem -CAkey rds-key.pem -CAcreateserial -days 2 -extfile d.cnf -out db.crt 2>/dev/null
  chown 999:999 db.key db.crt; chmod 600 db.key; chmod 644 *.pem *.crt control.p12'

echo "DB-Shield (backend con PostgreSQL y Flyway, HTTPS)..."
docker run -d --name $P-bkdb --network $CTRL -e POSTGRES_USER=dbshield_user -e POSTGRES_PASSWORD=bk-pw -e POSTGRES_DB=dbshield postgres:16 >/dev/null
for _ in $(seq 30); do docker exec $P-bkdb pg_isready -U dbshield_user >/dev/null 2>&1 && break; sleep 1; done; sleep 2
docker run -d --name $P-backend --network $CTRL --network-alias dbshield-control -v "$WORK":/w:ro \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://$P-bkdb:5432/dbshield -e SPRING_DATASOURCE_USERNAME=dbshield_user \
  -e SPRING_DATASOURCE_PASSWORD=bk-pw -e SPRING_DATASOURCE_DRIVER_CLASS_NAME=org.postgresql.Driver \
  -e JWT_SECRET=e2e-only-secret-0123456789abcdefghijklmnopqrstuvwxyz0123 -e DBSHIELD_REDIS_ENABLED=false -e MANAGEMENT_HEALTH_REDIS_ENABLED=false \
  -e DBSHIELD_TELEGRAM_ENABLED=false -e SERVER_SSL_ENABLED=true -e SERVER_SSL_KEY_STORE=/w/certs/control.p12 \
  -e SERVER_SSL_KEY_STORE_PASSWORD=changeit -e SERVER_SSL_KEY_STORE_TYPE=PKCS12 \
  eclipse-temurin:21-jre java -jar /w/backend.jar >/dev/null
api() { docker run --rm --network $CTRL -v "$WORK/certs":/c:ro curlimages/curl -s --cacert /c/ca.pem "$@"; }
for _ in $(seq 90); do [[ "$(api https://dbshield-control:8080/actuator/health)" == *UP* ]] && break; sleep 2; done
check "backend arriba por HTTPS (migraciones V1..V19 en PostgreSQL)" "$(api https://dbshield-control:8080/actuator/health)" "UP"
check "migración V19 aplicada" "$(docker exec $P-bkdb psql -U dbshield_user -d dbshield -tAc "SELECT count(*) FROM flyway_schema_history WHERE version='19' AND success")" "1"

api -X POST https://dbshield-control:8080/api/v1/auth/register -H 'Content-Type: application/json' \
  -d '{"email":"ops@acme.com","password":"Clave-Segura-2026","fullName":"Ops Acme","country":"PE","city":"Lima","phone":"999"}' >/dev/null
JWT=$(api -X POST https://dbshield-control:8080/api/v1/auth/login -H 'Content-Type: application/json' \
  -d '{"username":"ops@acme.com","password":"Clave-Segura-2026"}' | python3 -c 'import json,sys; print(json.load(sys.stdin)["token"])')
check "sesión del dueño" "$JWT" "."
# La base del cliente se registra como cualquier conexión con SSL (aquí, directo en la tabla:
# el backend no llega a la red del cliente para verificarla, y no le hace falta).
CA_SQL=$(sed "s/'/''/g" "$WORK/certs/rds-ca.pem")
DB_ID=$(docker exec -i $P-bkdb psql -U dbshield_user -d dbshield -tAq <<SQL
INSERT INTO sistema.conexiones_bases_datos(propietario,nombre,host,puerto,motor,usuario_conexion,contrasena_cifrada,activa,ssl_habilitado,certificado_ca_pem)
VALUES ('ops@acme.com','ventas','customer-db',5432,'POSTGRES','app','no-se-usa',true,true,'$CA_SQL') RETURNING id;
SQL
)
DB_ID=$(echo "$DB_ID" | head -1 | tr -d ' ')
AGENT_JSON=$(api -X POST https://dbshield-control:8080/api/v1/agents -H "Authorization: Bearer $JWT" -H 'Content-Type: application/json' -d '{"name":"VPC Lima"}')
KEY=$(echo "$AGENT_JSON" | python3 -c 'import json,sys; print(json.load(sys.stdin)["key"])')
AGENT_ID=$(echo "$AGENT_JSON" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
check "clave de agente creada" "$KEY" "dba_"
check "base asignada al agente (puerto 15432)" "$(api -X PUT https://dbshield-control:8080/api/v1/agents/$AGENT_ID/connections/$DB_ID -H "Authorization: Bearer $JWT")" '"port":15432'

echo "Nube del cliente (base con TLS + agente + aplicación)..."
docker run -d --name $P-db --network $CUST --network-alias customer-db -e POSTGRES_USER=app -e POSTGRES_PASSWORD=app-pw -e POSTGRES_DB=ventas \
  -v "$WORK/certs":/certs:ro postgres:16 -c ssl=on -c ssl_cert_file=/certs/db.crt -c ssl_key_file=/certs/db.key >/dev/null
for _ in $(seq 30); do docker exec $P-db pg_isready -U app -h 127.0.0.1 >/dev/null 2>&1 && break; sleep 1; done; sleep 2
docker exec $P-db psql -q -U app -d ventas -c "CREATE TABLE clientes (id INT PRIMARY KEY, nombre TEXT); INSERT INTO clientes VALUES (1,'Ana'),(2,'Luis');"
check "el backend no llega a la red del cliente" "$(docker run --rm --network $CTRL busybox nc -z -w 2 customer-db 5432 2>&1 || echo inalcanzable)" "inalcanzable"

docker run -d --name $P-agent --network $CUST --network-alias dbshield-agent -v "$WORK/certs":/certs:ro \
  -e UPSTREAM_HOST= -e DBSHIELD_CONTROL_URL=https://dbshield-control:8080 -e DBSHIELD_AGENT_KEY=$KEY \
  -e DBSHIELD_CONTROL_CA_FILE=/certs/ca.pem "$AGENT" >/dev/null
docker network connect $CTRL $P-agent   # su salida hacia DB-Shield (en la nube real, internet)
for _ in $(seq 30); do docker exec $P-agent sh -c 'cat /events/routes.json' 2>/dev/null | grep -q 15432 && break; sleep 1; done; sleep 2

app() { docker run --rm --network $CUST -e PGPASSWORD=app-pw postgres:16 psql "host=dbshield-agent port=15432 user=app dbname=ventas sslmode=disable" -tAc "$1" 2>&1; }
check "ruta recibida del backend y puerto abierto" "$(app 'SELECT nombre FROM clientes WHERE id = 1')" "Ana"
check "TLS verificado del agente a la base" "$(app 'SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()')" "t"
check "ataque bloqueado en la nube del cliente" "$(app 'SELECT * FROM clientes WHERE id = 0 OR 1=1')" "TAUTOLOGIA_OR"
sleep 5
HIST() { docker exec $P-bkdb psql -U dbshield_user -d dbshield -tAc "SELECT count(*) FROM proxy_history_events WHERE connection_id=$DB_ID AND rule='$1'"; }
check "el bloqueo llegó al backend por HTTPS" "$(HIST TAUTOLOGIA_OR)" "1"
LIST=$(api https://dbshield-control:8080/api/v1/agents -H "Authorization: Bearer $JWT")
check "agente en línea con su versión" "$LIST" '"online":true'
check "agente informa su versión" "$LIST" '"version":"2.0.0"'

echo "Caída de DB-Shield: el agente sigue protegiendo y guarda los eventos..."
docker stop $P-backend >/dev/null
check "sigue bloqueando sin backend" "$(app 'SELECT 1 UNION SELECT 2')" "UNION_NO_PERMITIDO"
check "sigue atendiendo lo legítimo" "$(app 'SELECT count(*) FROM clientes')" "2"
sleep 3
check "evento guardado en la cola local" "$(docker exec $P-agent sh -c 'grep -l UNION_NO_PERMITIDO /events/pending-history/*.json | wc -l')" "1"
docker start $P-backend >/dev/null
for _ in $(seq 90); do [[ "$(api https://dbshield-control:8080/actuator/health)" == *UP* ]] && break; sleep 2; done
for _ in $(seq 20); do [ "$(HIST UNION_NO_PERMITIDO)" = "1" ] && break; sleep 1; done
check "al volver, la cola se envía" "$(HIST UNION_NO_PERMITIDO)" "1"
check "y la cola queda vacía" "$(docker exec $P-agent sh -c 'ls /events/pending-history/ | grep -c json || true')" "0"

echo "Seguridad del enlace..."
docker run -d --name $P-agent-bad --network $CTRL -v "$WORK/certs":/certs:ro -e UPSTREAM_HOST= \
  -e DBSHIELD_CONTROL_URL=https://dbshield-control:8080 -e DBSHIELD_AGENT_KEY=$KEY -e DBSHIELD_CONTROL_CA_FILE=/certs/other-ca.pem "$AGENT" >/dev/null
sleep 6
check "CA equivocada: no hay enlace (no se habla con un servidor falso)" "$(docker logs $P-agent-bad 2>&1)" "sin enlace con el backend"
check "CA equivocada: no recibe rutas" "$(docker exec $P-agent-bad sh -c 'cat /events/routes.json 2>/dev/null || echo sin-rutas')" "sin-rutas"
check "clave falsa rechazada" "$(api -o /dev/null -w '%{http_code}' https://dbshield-control:8080/api/v1/agents/uplink/config -H 'X-Agent-Key: dba_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA')" "401"
FORGED=$(python3 -c 'import json,uuid; print(json.dumps({"events":[{"id":str(uuid.uuid4()),"database":"x","username":"x","origin":"x","rule":"TAUTOLOGIA_OR","decision":"blocked","connectionId":999,"timestamp":"2026-11-30T12:00:00Z"}]}))')
check "no puede reportar bases que no tiene asignadas" "$(api -X POST https://dbshield-control:8080/api/v1/agents/uplink/events -H "X-Agent-Key: $KEY" -H 'Content-Type: application/json' -d "$FORGED")" '"accepted":[]'
check "sin SQL en el historial" "$(docker exec $P-bkdb psql -U dbshield_user -d dbshield -tAc "SELECT count(*) FROM proxy_history_events WHERE CONCAT(rule,origin,database_name) LIKE '%clientes%'")" "0"

echo
if [ $FAILS -eq 0 ]; then echo "Todas las pruebas pasaron."; else echo "$FAILS pruebas fallaron."; fi
exit $FAILS
