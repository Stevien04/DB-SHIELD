#!/bin/bash
# Prueba de la extensión dbshield contra un PostgreSQL 16 real.
# Uso: integration.sh <imagen>   (por ejemplo dbshield-postgres:16)
# Crea un contenedor temporal, prueba como usuario de aplicación (sin superusuario) y
# lo elimina al final. No toca ninguna base existente.
set -uo pipefail
IMAGE=${1:-dbshield-postgres:16}
NAME=dbshield-ext-test-$$
EVENTS=$(mktemp -d)
chmod 777 "$EVENTS"
FAILS=0
# Los eventos los escribe el usuario postgres del contenedor: se leen y borran desde dentro.
trap 'docker exec $NAME rm -rf /events/pending-history /events/blocked.jsonl >/dev/null 2>&1; docker rm -f $NAME >/dev/null 2>&1; rm -rf "$EVENTS"' EXIT
ev() { docker exec $NAME bash -c "$1"; }

docker run -d --name $NAME -e POSTGRES_PASSWORD=pw-local-test -e POSTGRES_DB=ventas \
  -v "$EVENTS":/events "$IMAGE" >/dev/null
for _ in $(seq 60); do docker exec $NAME pg_isready -U postgres -d ventas -h 127.0.0.1 >/dev/null 2>&1 && break; sleep 1; done
sleep 1

admin() { docker exec -i $NAME psql -X -q -v ON_ERROR_STOP=1 -U postgres -d ventas -At "$@"; }
# Usuario de aplicación por TCP (como un cliente real) y sin superusuario.
app() { docker exec -i -e PGPASSWORD=app-pw $NAME psql -X -q -h 127.0.0.1 -U app -d ventas -At "$@" 2>&1; }

check() { # nombre, resultado obtenido, patrón esperado
  if [[ "$2" == *"$3"* ]]; then echo "  OK   $1"; else echo "  FALLA $1 -> $2"; FAILS=$((FAILS+1)); fi
}

admin <<'SQL'
CREATE ROLE app LOGIN PASSWORD 'app-pw';
CREATE TABLE clientes (id int PRIMARY KEY, nombre text, saldo int);
INSERT INTO clientes VALUES (1, 'Ana', 100), (2, 'Luis', 50);
GRANT SELECT, INSERT, UPDATE, DELETE ON clientes TO app;
SQL

echo "Extensión cargada:"
check "shared_preload_libraries" "$(admin -c 'SHOW shared_preload_libraries')" "dbshield"
check "CREATE EXTENSION (init)" "$(admin -c "SELECT extname FROM pg_extension WHERE extname='dbshield'")" "dbshield"
check "status()" "$(admin -c "SELECT value FROM dbshield.status() WHERE setting='rules'")" "10"

echo "Consultas legítimas del usuario app:"
check "SELECT con filtro" "$(app -c 'SELECT nombre FROM clientes WHERE id = 1')" "Ana"
check "UPDATE con WHERE" "$(app -c 'UPDATE clientes SET saldo = saldo - 1 WHERE id = 1' && echo hecho)" "hecho"
check "texto con OR 1=1 como dato" "$(app -c "SELECT 'x OR 1=1' AS t")" "x OR 1=1"
check "transacción" "$(app -c 'BEGIN; SELECT count(*) FROM clientes; COMMIT;')" "2"
check "SET contexto de app" "$(app -c "SET dbshield.usuario_app = 'maria@empresa.com'" && echo hecho)" "hecho"

echo "Ataques del usuario app (deben bloquearse antes de ejecutarse):"
check "OR 1=1" "$(app -c 'SELECT * FROM clientes WHERE id = 0 OR 1=1')" "Regla: TAUTOLOGIA_OR"
check "UNION" "$(app -c 'SELECT nombre FROM clientes WHERE id=1 UNION SELECT usename FROM pg_user')" "Regla: UNION_NO_PERMITIDO"
check "pg_sleep" "$(app -c 'SELECT pg_sleep(5)')" "Regla: FUNCION_PELIGROSA"
check "DELETE sin WHERE" "$(app -c 'DELETE FROM clientes')" "Regla: ESCRITURA_SIN_FILTRO"
check "DROP TABLE" "$(app -c 'DROP TABLE clientes')" "Regla: OPERACION_NO_PERMITIDA"
check "SET ROLE" "$(app -c 'SET ROLE postgres')" "Regla: CAMBIO_SEGURIDAD_NO_PERMITIDO"
check "SQLSTATE 42501" "$(app -v VERBOSITY=verbose -c 'SELECT 1 WHERE 1=0 OR true')" "42501"
check "CTE con DELETE oculto" "$(app -c 'WITH x AS (DELETE FROM clientes RETURNING *) SELECT * FROM x')" "Regla: ESCRITURA_SIN_FILTRO"
check "multi-sentencia: nada se ejecuta" "$(app -c 'UPDATE clientes SET saldo = 0 WHERE id = 2; SELECT pg_sleep(1)'; admin -c 'SELECT saldo FROM clientes WHERE id = 2')" "50"
check "protocolo extendido (\\bind)" "$(printf "SELECT * FROM clientes WHERE id = \$1 OR 1=1 \\\\bind 0 \\\\g\n" | app)" "Regla: TAUTOLOGIA_OR"
check "tabla intacta" "$(admin -c 'SELECT count(*) FROM clientes')" "2"

echo "Exenciones y modos:"
check "superusuario exento (DBA)" "$(admin -c 'SELECT count(*) FROM clientes WHERE 1=1 OR true')" "2"
admin -c "ALTER ROLE app SET dbshield.mode = 'detect'" 2>/dev/null
check "modo detect avisa y deja pasar" "$(app -c 'SELECT count(*) FROM clientes WHERE id = 0 OR 1=1')" "modo detección"
admin -c "ALTER ROLE app RESET dbshield.mode"
check "app no puede apagar la extensión" "$(app -c 'SET dbshield.enabled = off')" "permission denied"
check "inspect() sin ejecutar" "$(admin -c "SELECT dbshield.inspect('SELECT 1 UNION SELECT 2')")" "UNION_NO_PERMITIDO"

echo "Eventos (fuera de la transacción, formato del backend):"
sleep 0.5
BLOCKED=$(ev 'cat /events/pending-history/*.json' | grep -o '"decision":"blocked"' | wc -l)
check "eventos de bloqueo escritos ($BLOCKED)" "$([ "$BLOCKED" -ge 10 ] && echo si)" "si"
ONE=$(ev 'cat $(grep -l FUNCION_PELIGROSA /events/pending-history/*.json | head -1)')
check "evento con base y usuario" "$ONE" '"database":"ventas"'
check "evento con usuario de BD" "$ONE" '"username":"app"'
check "evento con agente pg-extension" "$ONE" '"agent":"pg-extension"'
check "evento con IP del cliente" "$ONE" '"origin":"127.0.0.1"'
check "evento sin SQL" "$(echo "$ONE" | grep -c pg_sleep)" "0"
app -c "SET dbshield.usuario_app = 'maria@empresa.com'" -c "SET dbshield.ip_cliente = '190.45.10.20'" -c "SELECT 1 FROM clientes WHERE id = 1 OR 2>1" >/dev/null
app -c "/* dbshield: usuario='juan@x.com', ip='8.8.8.8', ruta='/buscar' */ SELECT pg_sleep(1)" >/dev/null
sleep 0.3
check "contexto SET en el evento" "$(ev 'grep -h maria@empresa.com /events/pending-history/*.json')" '"clientIp":"190.45.10.20"'
check "contexto del SDK en el evento" "$(ev 'grep -h juan@x.com /events/pending-history/*.json')" '"appRoute":"/buscar"'
check "blocked.jsonl con los bloqueos" "$([ "$(ev 'wc -l < /events/blocked.jsonl')" -ge 11 ] && echo si)" "si"
check "detect se registra como allowed" "$(ev 'cat /events/pending-history/*.json' | grep -o '"decision":"allowed"' | wc -l)" "1"

echo "Auditoría (trigger, antes y después, solo inserción):"
admin -c "SELECT dbshield.audit_table('public.clientes', 'id')" >/dev/null
app -c "SET dbshield.usuario_app = 'maria@empresa.com'" -c "UPDATE clientes SET saldo = 75 WHERE id = 2" >/dev/null
app -c "INSERT INTO clientes VALUES (3, 'Eva', 10)" >/dev/null
app -c "DELETE FROM clientes WHERE id = 3" >/dev/null
check "UPDATE auditado con antes/después" "$(admin -c "SELECT antes->>'saldo' || '->' || (despues->>'saldo') FROM dbshield.audit_log WHERE operacion='UPDATE' AND clave='2'")" "50->75"
check "usuario de BD y de app" "$(admin -c "SELECT usuario_bd || '/' || usuario_app FROM dbshield.audit_log WHERE operacion='UPDATE'")" "app/maria@empresa.com"
check "INSERT y DELETE auditados" "$(admin -c "SELECT string_agg(operacion, ',' ORDER BY id) FROM dbshield.audit_log WHERE clave='3'")" "INSERT,DELETE"
check "app no lee la bitácora" "$(app -c 'SELECT count(*) FROM dbshield.audit_log')" "permission denied"
check "bitácora no se puede borrar" "$(admin -c 'DELETE FROM dbshield.audit_log' 2>&1)" "solo inserción"
check "bitácora no se puede truncar" "$(admin -c 'TRUNCATE dbshield.audit_log' 2>&1)" "solo inserción"

echo "Cuarentena automática (la fila no se escribe):"
admin -c "SELECT dbshield.protect_table('public.clientes', 'id')" >/dev/null
check "detector: inyección guardada" "$(admin -c "SELECT dbshield.suspicious_value(\$\$x' OR '1'='1\$\$)")" "INYECCION_SQL:TAUTOLOGIA_OR"
check "detector: DROP encadenado" "$(admin -c "SELECT dbshield.suspicious_value(\$\$x'; DROP TABLE clientes; --\$\$)")" "INYECCION_SQL:OPERACION_NO_PERMITIDA"
check "detector: XSS" "$(admin -c "SELECT dbshield.suspicious_value('<img src=x onerror=alert(1)>')")" "XSS"
check "detector: texto normal (O'Brien)" "$(admin -c "SELECT coalesce(dbshield.suspicious_value(\$\$O'Brien; calle 5 -- piso 2\$\$), 'limpio')")" "limpio"
check "detector: texto con 'or'" "$(admin -c "SELECT coalesce(dbshield.suspicious_value('rock or roll and select music'), 'limpio')")" "limpio"
OUT=$(app -c "INSERT INTO clientes VALUES (4, \$\$x' OR '1'='1\$\$, 0)")
check "INSERT malicioso retenido (aviso)" "$OUT" "cuarentena"
check "la fila no llegó a la tabla" "$(admin -c 'SELECT count(*) FROM clientes WHERE id = 4')" "0"
app -c "UPDATE clientes SET nombre = '<script>alert(1)</script>' WHERE id = 1" >/dev/null
check "UPDATE malicioso retenido" "$(admin -c 'SELECT nombre FROM clientes WHERE id = 1')" "Ana"
check "registro en cuarentena" "$(admin -c "SELECT string_agg(operacion || ':' || motivo || ':' || usuario_bd, ',' ORDER BY id) FROM dbshield.quarantine")" "INSERT:INYECCION_SQL:TAUTOLOGIA_OR:app,UPDATE:XSS:app"
check "app no puede saltarse la cuarentena" "$(app -c 'SET dbshield.restaurando = on')" "permission denied"
check "app no puede restaurar" "$(app -c 'SELECT dbshield.quarantine_restore(1)')" "permission denied"
admin -c "CREATE ROLE gestor LOGIN PASSWORD 'g-pw'; SELECT dbshield.grant_access('gestor')" >/dev/null
gestor() { docker exec -i -e PGPASSWORD=g-pw $NAME psql -X -q -h 127.0.0.1 -U gestor -d ventas -At "$@" 2>&1; }
check "gestor autorizado restaura el INSERT" "$(gestor -c 'SELECT dbshield.quarantine_restore(1)'; admin -c 'SELECT count(*) FROM clientes WHERE id = 4')" "1"
check "gestor depura el UPDATE" "$(gestor -c 'SELECT dbshield.quarantine_purge(2)'; admin -c "SELECT estado || ':' || coalesce(datos::text,'sin datos') FROM dbshield.quarantine WHERE id = 2")" "DEPURADO:sin datos"
check "la fila original sigue intacta" "$(admin -c 'SELECT nombre FROM clientes WHERE id = 1')" "Ana"
check "restauración auditada" "$(admin -c "SELECT usuario_bd FROM dbshield.audit_log WHERE operacion='INSERT' AND clave='4'")" "gestor"
admin -c "DELETE FROM clientes WHERE id = 4" >/dev/null

echo "Monitoreo de salida (lectura masiva):"
admin -c "CREATE TABLE logs AS SELECT g AS id FROM generate_series(1, 1500) g; GRANT SELECT ON logs TO app" >/dev/null
app -c "SELECT count(*) FROM logs WHERE id > 0" >/dev/null
app -c "SELECT * FROM logs WHERE id > 0" >/dev/null
sleep 0.3
MASS=$(ev 'grep -h LECTURA_MASIVA /events/pending-history/*.json')
check "alerta LECTURA_MASIVA" "$MASS" '"rows":1500'
check "con operación y tabla" "$MASS" '"tables":["public.logs"]'
check "con duración" "$MASS" '"durationMs":'
check "un count(*) no es lectura masiva" "$(echo "$MASS" | wc -l)" "1"

echo
if [ $FAILS -eq 0 ]; then echo "Todas las pruebas pasaron."; else echo "$FAILS pruebas fallaron."; fi
exit $FAILS
