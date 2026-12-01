#!/bin/bash
# DB-Shield DENTRO del motor del usuario, de extremo a extremo:
# - "db-shield.lat": backend real (jar) con PostgreSQL, migraciones Flyway y HTTPS (CA propia).
# - "Servidor del usuario": PostgreSQL 16 con la extensión y MySQL 8.0 con el plugin. Cada uno
#   revisa y bloquea dentro del motor y avisa al panel por HTTPS saliente.
# Uso: dbshield-rs/test/engine_e2e.sh [--keep]   (--keep deja todo arriba y sirve el panel en :8088)
set -uo pipefail
cd "$(dirname "$0")"
ROOT=$(cd ../.. && pwd)
KEEP=${1:-}
P=dbs-eng
CTRL=$P-control
USERNET=$P-user
WORK=/tmp/dbs-eng-work
FAILS=0
cleanup() {
  docker rm -f $P-bkdb $P-backend $P-pg $P-my $P-web >/dev/null 2>&1
  docker network rm $CTRL $USERNET >/dev/null 2>&1
  docker run --rm -v /tmp:/t busybox rm -rf /t/dbs-eng-work >/dev/null 2>&1
}
cleanup
[ "$KEEP" = "--keep" ] || trap cleanup EXIT
check() { if [[ "$2" == *"$3"* ]]; then echo "  OK   $1"; else echo "  FALLA $1 -> $2"; FAILS=$((FAILS+1)); fi; }
mkdir -p $WORK/certs; chmod 777 $WORK
docker network create $CTRL >/dev/null; docker network create $USERNET >/dev/null

docker run --rm -v $WORK/certs:/c -w /c rust:1.91-bookworm bash -c '
  openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=dbshield-ca" -keyout ca-key.pem -out ca.pem 2>/dev/null
  openssl req -newkey rsa:2048 -nodes -subj "/CN=dbshield-control" -keyout control.key -out control.csr 2>/dev/null
  printf "subjectAltName=DNS:dbshield-control\n" > c.cnf
  openssl x509 -req -in control.csr -CA ca.pem -CAkey ca-key.pem -CAcreateserial -days 2 -extfile c.cnf -out control.crt 2>/dev/null
  openssl pkcs12 -export -in control.crt -inkey control.key -out control.p12 -passout pass:changeit -name control
  chmod 644 *'
cp $ROOT/backend/target/backend-0.0.1-SNAPSHOT.jar $WORK/backend.jar

echo "db-shield.lat (backend + PostgreSQL + HTTPS)..."
docker run -d --name $P-bkdb --network $CTRL -e POSTGRES_USER=dbshield_user -e POSTGRES_PASSWORD=bk-pw -e POSTGRES_DB=dbshield postgres:16 >/dev/null
for _ in $(seq 30); do docker exec $P-bkdb pg_isready -U dbshield_user >/dev/null 2>&1 && break; sleep 1; done; sleep 2
docker run -d --name $P-backend --network $CTRL --network-alias dbshield-control -v $WORK:/w:ro \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://$P-bkdb:5432/dbshield -e SPRING_DATASOURCE_USERNAME=dbshield_user \
  -e SPRING_DATASOURCE_PASSWORD=bk-pw -e SPRING_DATASOURCE_DRIVER_CLASS_NAME=org.postgresql.Driver \
  -e JWT_SECRET=e2e-only-secret-0123456789abcdefghijklmnopqrstuvwxyz0123 -e DBSHIELD_REDIS_ENABLED=false -e MANAGEMENT_HEALTH_REDIS_ENABLED=false -e DBSHIELD_ALLOWED_ORIGINS=http://127.0.0.1:8088 \
  -e DBSHIELD_TELEGRAM_ENABLED=false -e SERVER_SSL_ENABLED=true -e SERVER_SSL_KEY_STORE=/w/certs/control.p12 \
  -e SERVER_SSL_KEY_STORE_PASSWORD=changeit -e SERVER_SSL_KEY_STORE_TYPE=PKCS12 \
  eclipse-temurin:21-jre java -jar /w/backend.jar >/dev/null
api() { docker run --rm --network $CTRL -v $WORK/certs:/c:ro curlimages/curl -s --cacert /c/ca.pem "$@"; }
for _ in $(seq 90); do [[ "$(api https://dbshield-control:8080/actuator/health)" == *UP* ]] && break; sleep 2; done
check "backend arriba (migración V20 en PostgreSQL)" "$(docker exec $P-bkdb psql -U dbshield_user -d dbshield -tAc "SELECT success FROM flyway_schema_history WHERE version='20'")" "t"
api -X POST https://dbshield-control:8080/api/v1/auth/register -H 'Content-Type: application/json' \
  -d '{"email":"ops@acme.com","password":"Clave-Segura-2026","fullName":"Ops Acme","country":"PE","city":"Lima","phone":"999"}' >/dev/null
JWT=$(api -X POST https://dbshield-control:8080/api/v1/auth/login -H 'Content-Type: application/json' \
  -d '{"username":"ops@acme.com","password":"Clave-Segura-2026"}' | python3 -c 'import json,sys; print(json.load(sys.stdin)["token"])')
ids=$(docker exec -i $P-bkdb psql -U dbshield_user -d dbshield -tAq <<SQL
INSERT INTO sistema.conexiones_bases_datos(propietario,nombre,host,puerto,motor,usuario_conexion,contrasena_cifrada,activa,ssl_habilitado)
VALUES ('ops@acme.com','ventas','user-pg',5432,'POSTGRES','app','no-se-usa',true,false),
       ('ops@acme.com','tienda','user-mysql',3306,'MYSQL','app','no-se-usa',true,false) RETURNING id;
SQL
)
PG_ID=$(echo "$ids" | sed -n 1p | tr -d ' '); MY_ID=$(echo "$ids" | sed -n 2p | tr -d ' ')
J() { python3 -c "import json,sys; print(json.load(sys.stdin)$1)"; }
check "las dos bases aparecen sin protección" "$(api https://dbshield-control:8080/api/v1/protection -H "Authorization: Bearer $JWT")" '"mode":"NONE"'
KEY_PG=$(api -X POST https://dbshield-control:8080/api/v1/protection/$PG_ID/engine -H "Authorization: Bearer $JWT" | J '["key"]')
KEY_MY=$(api -X POST https://dbshield-control:8080/api/v1/protection/$MY_ID/engine -H "Authorization: Bearer $JWT" | J '["key"]')
check "clave del motor PostgreSQL" "$KEY_PG" "dba_"
check "clave del motor MySQL" "$KEY_MY" "dba_"

echo "Servidor del usuario: PostgreSQL 16 con la extensión DB-Shield..."
docker run -d --name $P-pg --network $USERNET --network-alias user-pg -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD=pg-pw -e POSTGRES_DB=ventas \
  -v $WORK/certs/ca.pem:/certs/ca.pem:ro dbshield-postgres:16 postgres -c shared_preload_libraries=dbshield \
  -c dbshield.control_url=https://dbshield-control:8080 -c dbshield.agent_key=$KEY_PG -c dbshield.control_ca_file=/certs/ca.pem >/dev/null
docker network connect $CTRL $P-pg   # su salida a internet (en la realidad, db-shield.lat)
for _ in $(seq 40); do docker exec $P-pg pg_isready -U postgres -h 127.0.0.1 >/dev/null 2>&1 && break; sleep 1; done; sleep 3
docker exec $P-pg psql -q -U postgres -d ventas -c "CREATE ROLE app LOGIN PASSWORD 'app-pw'; CREATE TABLE clientes (id INT PRIMARY KEY, nombre TEXT); INSERT INTO clientes VALUES (1,'Ana'),(2,'Luis'); GRANT SELECT, INSERT, UPDATE, DELETE ON clientes TO app;"
pga() { docker run --rm --network $USERNET -e PGPASSWORD=app-pw postgres:16 psql -h user-pg -U app -d ventas -tAc "$1" 2>&1; }
check "PG: la app va directo a la base y lo legítimo funciona" "$(pga 'SELECT nombre FROM clientes WHERE id = 1')" "Ana"
check "PG: ataque bloqueado dentro del motor" "$(pga 'SELECT * FROM clientes WHERE id = 0 OR 1=1')" "Regla: TAUTOLOGIA_OR"
check "PG: DELETE sin WHERE bloqueado" "$(pga 'DELETE FROM clientes')" "ESCRITURA_SIN_FILTRO"

echo "Servidor del usuario: MySQL 8.0 con el plugin DB-Shield..."
mkdir -p $WORK/mysql; tar -xzf $ROOT/dbshield-rs/dist-descargas/dbshield-mysql8-linux-x86_64.tar.gz -C $WORK/mysql 2>/dev/null || cp $ROOT/dbshield-rs/mysql_plugin/out/dbshield.so $WORK/mysql/
printf "mode = block\nexempt_users = root\nevents_dir = /var/lib/mysql-files/dbshield_events\ncontrol_url = https://dbshield-control:8080\nagent_key = %s\ncontrol_ca_file = /certs/ca.pem\n" "$KEY_MY" > $WORK/mysql/dbshield.cnf
docker run -d --name $P-my --network $USERNET --network-alias user-mysql -e MYSQL_ROOT_PASSWORD=root-pw -e MYSQL_DATABASE=tienda -e MYSQL_USER=app -e MYSQL_PASSWORD=app-pw \
  -v $WORK/mysql/dbshield.so:/usr/lib64/mysql/plugin/dbshield.so:ro -v $WORK/mysql/dbshield.cnf:/etc/mysql/dbshield.cnf:ro -v $WORK/certs/ca.pem:/certs/ca.pem:ro mysql:8.0 >/dev/null
docker network connect $CTRL $P-my
for _ in $(seq 60); do docker exec $P-my mysql -uroot -proot-pw -e 'SELECT 1' >/dev/null 2>&1 && break; sleep 2; done
docker exec $P-my mysql -uroot -proot-pw -e "CREATE TABLE tienda.productos (id INT PRIMARY KEY, nombre VARCHAR(50)); INSERT INTO tienda.productos VALUES (1,'Mouse'),(2,'Teclado'); INSTALL PLUGIN dbshield SONAME 'dbshield.so';" 2>&1 | grep -v Warning
mya() { docker run --rm --network $USERNET mysql:8.0 mysql -h user-mysql -uapp -papp-pw --get-server-public-key --ssl-mode=DISABLED tienda -N -e "$1" 2>&1 | grep -v 'Using a password'; }
check "MySQL: la app va directo y lo legítimo funciona" "$(mya 'SELECT nombre FROM productos WHERE id = 2')" "Teclado"
check "MySQL: ataque bloqueado dentro del motor" "$(mya 'SELECT * FROM productos WHERE id = 0 OR 1=1')" "Regla: TAUTOLOGIA_OR"
check "MySQL: SLEEP bloqueado" "$(mya 'SELECT SLEEP(5)')" "FUNCION_PELIGROSA"

echo "Avisos en db-shield.lat..."
HIST() { docker exec $P-bkdb psql -U dbshield_user -d dbshield -tAc "SELECT count(*) FROM proxy_history_events WHERE connection_id=$1 AND decision='blocked'"; }
for _ in $(seq 30); do [ "$(HIST $PG_ID)" -ge 2 ] && [ "$(HIST $MY_ID)" -ge 2 ] && break; sleep 1; done
check "bloqueos de la extensión en el panel" "$(HIST $PG_ID)" "2"
check "bloqueos del plugin en el panel" "$(HIST $MY_ID)" "2"
sleep 11
OV=$(api https://dbshield-control:8080/api/v1/protection -H "Authorization: Bearer $JWT")
PGROW=$(echo "$OV" | python3 -c "import json,sys; print(json.dumps([r for r in json.load(sys.stdin) if r['id']==$PG_ID][0]))")
MYROW=$(echo "$OV" | python3 -c "import json,sys; print(json.dumps([r for r in json.load(sys.stdin) if r['id']==$MY_ID][0]))")
check "extensión conectada (modo ENGINE, en línea)" "$PGROW" '"online": true'
check "extensión informa su PostgreSQL" "$PGROW" '"serverVersion": "PostgreSQL 16'
check "plugin conectado (modo ENGINE, en línea)" "$MYROW" '"online": true'
check "contador de bloqueos de hoy" "$PGROW" '"blockedToday": 2'
check "dbshield.status() muestra el enlace" "$(docker exec $P-pg psql -U postgres -d ventas -tAc "SELECT value FROM dbshield.status() WHERE setting='uplink'")" "activo"
check "sin SQL en el historial" "$(docker exec $P-bkdb psql -U dbshield_user -d dbshield -tAc "SELECT count(*) FROM proxy_history_events WHERE CONCAT(rule,origin,database_name,database_user) LIKE '%clientes%'")" "0"

echo "db-shield.lat caído: el motor sigue bloqueando y guarda los avisos..."
docker stop $P-backend >/dev/null
check "PG sigue bloqueando sin el panel" "$(pga 'SELECT 1 UNION SELECT 2')" "UNION_NO_PERMITIDO"
check "MySQL sigue bloqueando sin el panel" "$(mya 'SELECT 1 UNION SELECT 2')" "UNION_NO_PERMITIDO"
sleep 3
check "aviso guardado en el servidor PostgreSQL" "$(docker exec $P-pg sh -c 'ls /var/lib/postgresql/data/dbshield_events/pending-history | wc -l')" "1"
docker start $P-backend >/dev/null
for _ in $(seq 90); do [[ "$(api https://dbshield-control:8080/actuator/health)" == *UP* ]] && break; sleep 2; done
for _ in $(seq 30); do [ "$(HIST $PG_ID)" -ge 3 ] && [ "$(HIST $MY_ID)" -ge 3 ] && break; sleep 1; done
check "al volver, llegan los avisos de PostgreSQL" "$(HIST $PG_ID)" "3"
check "al volver, llegan los avisos de MySQL" "$(HIST $MY_ID)" "3"

echo "Clave regenerada: la anterior deja de servir..."
# El backend se reinició: las sesiones anteriores ya no valen.
JWT=$(api -X POST https://dbshield-control:8080/api/v1/auth/login -H 'Content-Type: application/json' \
  -d '{"username":"ops@acme.com","password":"Clave-Segura-2026"}' | python3 -c 'import json,sys; print(json.load(sys.stdin)["token"])')
NEW=$(api -X POST https://dbshield-control:8080/api/v1/protection/$PG_ID/engine -H "Authorization: Bearer $JWT" | J '["key"]')
check "la clave vieja ya no entra" "$(api -o /dev/null -w '%{http_code}' https://dbshield-control:8080/api/v1/agents/uplink/config -H "X-Agent-Key: $KEY_PG")" "401"
check "la nueva sí" "$(api -o /dev/null -w '%{http_code}' https://dbshield-control:8080/api/v1/agents/uplink/config -H "X-Agent-Key: $NEW")" "200"

if [ "$KEEP" = "--keep" ]; then
  printf 'server { listen 80; root /usr/share/nginx/html; location / { try_files $uri /index.html; }\n location /api/v1/ { proxy_pass https://dbshield-control:8080; proxy_ssl_verify off; proxy_set_header Host $host; proxy_buffering off; } }\n' > $WORK/web.conf
  docker run -d --name $P-web --network $CTRL -p 127.0.0.1:8088:80 -v $ROOT/frontend/dist:/usr/share/nginx/html:ro -v $WORK/web.conf:/etc/nginx/conf.d/default.conf:ro nginx:1.27-alpine >/dev/null
  echo "Panel de prueba: http://127.0.0.1:8088  (ops@acme.com / Clave-Segura-2026)"
fi
echo
if [ $FAILS -eq 0 ]; then echo "Todas las pruebas pasaron."; else echo "$FAILS pruebas fallaron."; fi
exit $FAILS
