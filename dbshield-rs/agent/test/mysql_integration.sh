#!/bin/bash
# Prueba del agente DB-Shield con MySQL 8 y MariaDB 11 reales.
# Uso: mysql_integration.sh [imagen-del-agente]   (por defecto dbshield-agent:2.0.0)
# Todo es temporal (red, contenedores, certificados) y se elimina al final.
set -uo pipefail
AGENT=${1:-dbshield-agent:2.0.0}
P=dbs-my-$$
NET=$P-net
WORK=$(mktemp -d)
chmod 777 "$WORK"
FAILS=0
cleanup() {
  docker rm -f $P-mysql $P-maria $P-agent $P-agent-maria >/dev/null 2>&1
  docker network rm $NET >/dev/null 2>&1
  docker run --rm -v "$WORK":/w busybox rm -rf /w/events /w/certs >/dev/null 2>&1
  rm -rf "$WORK"
}
trap cleanup EXIT
check() { if [[ "$2" == *"$3"* ]]; then echo "  OK   $1"; else echo "  FALLA $1 -> $2"; FAILS=$((FAILS+1)); fi; }
docker network create $NET >/dev/null

# Certificados para la ruta TLS (CA propia y servidor "mysql-tls").
mkdir -p "$WORK/certs" "$WORK/events"; chmod 777 "$WORK/events"
docker run --rm -v "$WORK/certs":/c -w /c rust:1.91-bookworm bash -c '
  openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=dbshield-test-ca" -keyout ca-key.pem -out ca.pem 2>/dev/null
  openssl req -newkey rsa:2048 -nodes -subj "/CN=mysql-tls" -keyout server-key.pem -out server.csr 2>/dev/null
  printf "subjectAltName=DNS:mysql-tls\n" > ext.cnf
  openssl x509 -req -in server.csr -CA ca.pem -CAkey ca-key.pem -CAcreateserial -days 2 -extfile ext.cnf -out server-cert.pem 2>/dev/null
  chmod 644 *.pem'

docker run -d --name $P-mysql --network $NET --network-alias mysql-tls -e MYSQL_ROOT_PASSWORD=root-pw -e MYSQL_DATABASE=ventas \
  -e MYSQL_USER=app -e MYSQL_PASSWORD=app-pw -v "$WORK/certs":/certs:ro mysql:8.0 \
  --ssl-ca=/certs/ca.pem --ssl-cert=/certs/server-cert.pem --ssl-key=/certs/server-key.pem >/dev/null
docker run -d --name $P-maria --network $NET -e MARIADB_ROOT_PASSWORD=root-pw -e MARIADB_DATABASE=ventas \
  -e MARIADB_USER=app -e MARIADB_PASSWORD=app-pw mariadb:11 >/dev/null
for _ in $(seq 90); do
  docker exec $P-mysql mysql -uroot -proot-pw -e 'SELECT 1' >/dev/null 2>&1 && \
  docker exec $P-maria mariadb -uroot -proot-pw -e 'SELECT 1' >/dev/null 2>&1 && break; sleep 2
done
SETUP="CREATE TABLE ventas.clientes (id INT PRIMARY KEY, nombre VARCHAR(50), saldo INT);
       INSERT INTO ventas.clientes VALUES (1,'Ana',100),(2,'Luis',50);"
docker exec $P-mysql mysql -uroot -proot-pw -e "$SETUP" 2>/dev/null
docker exec $P-maria mariadb -uroot -proot-pw -e "$SETUP" 2>/dev/null

# Ruta TLS hacia MySQL (como una base en la nube): CA propia y nombre verificado.
python3 - "$WORK" <<'PY'
import json, sys
w = sys.argv[1]
ca = open(w + '/certs/ca.pem').read()
json.dump([{"id": 7, "engine": "mysql", "listenPort": 15440, "targetHost": "mysql-tls", "targetPort": 3306,
            "database": "ventas", "user": "app", "sslCaPem": ca, "revision": "r1"}], open(w + '/events/routes.json', 'w'))
PY

docker run -d --name $P-agent --network $NET --network-alias agent -e UPSTREAM_HOST=nadie -e MYSQL_UPSTREAM_HOST=mysql-tls \
  -v "$WORK/events":/events "$AGENT" >/dev/null
docker run -d --name $P-agent-maria --network $NET --network-alias agent-maria -e UPSTREAM_HOST=nadie \
  -e MYSQL_UPSTREAM_HOST=$P-maria -e EVENTS_DIR=/events/maria -v "$WORK/events":/events "$AGENT" >/dev/null
sleep 4

# Cliente mysql (8.0) a través del agente. caching_sha2_password sin TLS necesita la clave pública del servidor.
my() { docker run --rm -i --network $NET mysql:8.0 mysql -h "$1" -P "$2" -uapp -papp-pw --get-server-public-key --ssl-mode=DISABLED ventas -N -e "$3" 2>&1 | grep -v 'Using a password'; }

echo "MySQL 8 (agente → MySQL local):"
check "consulta legítima" "$(my agent 3306 'SELECT nombre FROM clientes WHERE id = 1')" "Ana"
check "UPDATE con WHERE" "$(my agent 3306 'UPDATE clientes SET saldo = saldo - 1 WHERE id = 1; SELECT saldo FROM clientes WHERE id = 1')" "99"
check "OR 1=1 bloqueado" "$(my agent 3306 'SELECT * FROM clientes WHERE id = 0 OR 1=1')" "Regla: TAUTOLOGIA_OR"
check "código 1227 / 42000" "$(my agent 3306 "SELECT * FROM clientes WHERE nombre = '' OR 'a'='a'")" "ERROR 1227 (42000)"
check "|| como OR" "$(my agent 3306 'SELECT * FROM clientes WHERE id = 0 || 1=1')" "TAUTOLOGIA_OR"
check "UNION bloqueado" "$(my agent 3306 'SELECT nombre FROM clientes UNION SELECT user FROM mysql.user')" "UNION_NO_PERMITIDO"
check "SLEEP bloqueado" "$(my agent 3306 'SELECT SLEEP(5)')" "FUNCION_PELIGROSA"
check "comentario ejecutable /*! */" "$(my agent 3306 'SELECT 1 /*!50000 UNION SELECT 2 */')" "SQL_INVALIDO"
check "DELETE sin WHERE" "$(my agent 3306 'DELETE FROM clientes')" "ESCRITURA_SIN_FILTRO"
check "multi-sentencia con DROP" "$(my agent 3306 'SELECT 1; DROP TABLE clientes')" "OPERACION_NO_PERMITIDA"
check "la tabla sigue intacta" "$(my agent 3306 'SELECT COUNT(*) FROM clientes')" "2"
check "sesión sigue viva tras un bloqueo" "$(my agent 3306 'SELECT * FROM clientes WHERE id=0 OR 1=1' >/dev/null; my agent 3306 "SELECT 1 FROM clientes WHERE id=1 OR 1=1; SELECT 'sigo'" )" "TAUTOLOGIA_OR"
check "contraseña incorrecta rechazada" "$(docker run --rm --network $NET mysql:8.0 mysql -h agent -uapp -pmala --get-server-public-key --ssl-mode=DISABLED ventas -e 'SELECT 1' 2>&1)" "Access denied"
check "contexto @dbshield_usuario_app" "$(my agent 3306 "SET @dbshield_usuario_app = 'maria@empresa.com'; SET @dbshield_ip_cliente = '190.45.10.20'; SELECT * FROM clientes WHERE id = 1 OR 2>1")" "TAUTOLOGIA_OR"

echo "Sentencias preparadas (COM_STMT_PREPARE):"
PREP=$(docker run --rm --network $NET python:3.12-slim bash -c 'pip install -q --disable-pip-version-check mysql-connector-python==9.1.0 2>/dev/null; python -I - <<PY
import mysql.connector as m
c = m.connect(host="agent", port=3306, user="app", password="app-pw", database="ventas", ssl_disabled=True, use_pure=True)  # conector puro; la caché de caching_sha2 ya quedó cargada por el cliente mysql
cur = c.cursor(prepared=True)
cur.execute("SELECT nombre FROM clientes WHERE id = %s", (2,))
print("legitima", cur.fetchall())
try:
    cur.execute("SELECT nombre FROM clientes WHERE id = %s OR 1=1", (2,))
    print("NO BLOQUEADA", cur.fetchall())
except m.Error as e:
    print("bloqueada", e.errno, e.msg)
cur.execute("SELECT %s", ("x OR 1=1",))
print("dato", cur.fetchall())
PY')
check "preparada legítima" "$PREP" "legitima [('Luis',)]"
check "preparada con OR 1=1 bloqueada" "$PREP" "bloqueada 1227"
check "OR 1=1 como parámetro es solo un dato" "$PREP" "dato [('x OR 1=1',)]"

echo "MariaDB 11 (agente → MariaDB):"
mm() { docker run --rm -i --network $NET mariadb:11 mariadb -h agent-maria -uapp -papp-pw --skip-ssl ventas -N -e "$1" 2>&1; }
check "consulta legítima" "$(mm 'SELECT nombre FROM clientes WHERE id = 2')" "Luis"
check "OR 1=1 bloqueado" "$(mm 'SELECT * FROM clientes WHERE id = 0 OR 1=1')" "TAUTOLOGIA_OR"
check "/*M! */ bloqueado" "$(mm 'SELECT 1 /*M!100100 UNION SELECT 2 */')" "SQL_INVALIDO"
check "BENCHMARK bloqueado" "$(mm "SELECT BENCHMARK(1000000, MD5('a'))")" "FUNCION_PELIGROSA"

echo "Ruta TLS (base en la nube; CA propia verificada):"
check "consulta por TLS" "$(my agent 15440 'SELECT nombre FROM clientes WHERE id = 1')" "Ana"
check "TLS real hacia MySQL" "$(my agent 15440 "SHOW SESSION STATUS LIKE 'Ssl_version'")" "TLSv1."
check "ataque bloqueado en la ruta" "$(my agent 15440 'SELECT * FROM clientes WHERE id = 0 OR 1=1')" "TAUTOLOGIA_OR"
check "usuario distinto rechazado" "$(docker run --rm --network $NET mysql:8.0 mysql -h agent -P 15440 -uroot -proot-pw --get-server-public-key --ssl-mode=DISABLED ventas -e 'SELECT 1' 2>&1)" "USUARIO_O_BASE_NO_CORRESPONDE"
check "cambio de base rechazado" "$(my agent 15440 'USE mysql')" "ERROR"

echo "Eventos (sin SQL, motor correcto):"
sleep 0.5
# Un evento por línea.
EV=$(docker run --rm -v "$WORK/events":/e busybox sh -c 'for f in /e/pending-history/*.json; do cat "$f"; echo; done')
EVM=$(docker run --rm -v "$WORK/events":/e busybox sh -c 'for f in /e/maria/pending-history/*.json; do cat "$f"; echo; done')
check "bloqueos MySQL registrados" "$([ "$(echo "$EV" | grep -o '"decision":"blocked"' | wc -l)" -ge 10 ] && echo si)" "si"
check "motor mysql" "$EV" '"engine":"mysql"'
check "motor mariadb" "$EVM" '"engine":"mariadb"'
check "contexto de la app en el bloqueo" "$(echo "$EV" | grep TAUTOLOGIA_OR | grep maria@empresa.com)" '"clientIp":"190.45.10.20"'
check "evento de la ruta con connectionId" "$EV" '"connectionId":7'
check "sin SQL en los eventos" "$(echo "$EV$EVM" | grep -ci 'SLEEP(\|mysql.user\|MD5(\|clientes')" "0"

echo
if [ $FAILS -eq 0 ]; then echo "Todas las pruebas pasaron."; else echo "$FAILS pruebas fallaron."; fi
exit $FAILS
