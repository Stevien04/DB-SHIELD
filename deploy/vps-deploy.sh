#!/bin/bash
# =============================================================================
# DB-Shield · Script de despliegue en el VPS de producción
#
# Lo ejecuta el workflow "07. Despliegue Continuo (CD) al VPS" a través de una
# llave SSH restringida (command="..." en authorized_keys): esa llave no puede
# abrir una terminal ni ejecutar otra cosa que este script.
#
# Entrada (stdin): un .tar.gz con
#     backend.jar          -> jar de Spring Boot ya compilado
#     frontend/            -> contenido de frontend/dist (Vite)
# Argumento: el commit desplegado (SSH_ORIGINAL_COMMAND o $1).
#
# Pasos: respaldo (BD + jar + frontend) -> reemplazo -> recreación del backend
# -> espera a "healthy" -> recarga de Nginx. Si el backend no queda sano,
# restaura automáticamente la versión anterior.
#
# Instalación: /opt/dbshield/deploy.sh (ver DEPLOYMENT_VPS.md).
# =============================================================================
set -euo pipefail

RELEASE_DIR=/opt/dbshield/releases/20261003-current
BACKUP_ROOT=/opt/dbshield/backups/deploys
COMPOSE="docker compose -f $RELEASE_DIR/compose.yml"
KEEP_BACKUPS=5
HEALTH_TIMEOUT=240
MAX_UPLOAD=400M

log() { echo "[$(date -u +%H:%M:%S)] $*"; }
fail() { echo "::error::$*"; exit 1; }

COMMIT=$(printf '%s' "${SSH_ORIGINAL_COMMAND:-${1:-manual}}" | tr -cd 'a-zA-Z0-9' | cut -c1-40)
COMMIT=${COMMIT:-manual}

# ---------------------------------------------------------------- modo "backup"
# Usado por el workflow 03: vuelca la base de producción (pg_dump -Fc) a stdout y
# conserva una copia local con rotación. No recibe nada por stdin.
if [ "$COMMIT" = "backup" ]; then
  exec 9>/var/lock/dbshield-deploy.lock
  flock -w 600 9 || fail "No se pudo obtener el bloqueo (despliegue en curso)."
  DAILY=/opt/dbshield/backups/daily
  mkdir -p "$DAILY"
  FILE="$DAILY/dbshield-$(date -u +%Y%m%d-%H%M%S).dump"
  docker exec dbshield-internal-db-1 sh -c 'pg_dump -U "$POSTGRES_USER" -d dbshield -Fc' > "$FILE.tmp"
  mv "$FILE.tmp" "$FILE"
  sha256sum "$FILE" | sed "s#$DAILY/##" > "$FILE.sha256"
  ls -1t "$DAILY"/*.dump | tail -n +8 | while read -r old; do rm -f "$old" "$old.sha256"; done
  echo "$(date -u +%Y%m%d-%H%M%S) backup $(basename "$FILE") $(stat -c %s "$FILE")" >> /opt/dbshield/backups.log
  cat "$FILE"
  exit 0
fi

exec 9>/var/lock/dbshield-deploy.lock
flock -n 9 || fail "Ya hay otro despliegue en curso."
STAMP=$(date -u +%Y%m%d-%H%M%S)
BACKUP="$BACKUP_ROOT/$STAMP-${COMMIT:0:7}"
WORK=$(mktemp -d /opt/dbshield/.deploy-in.XXXXXX)
trap 'rm -rf "$WORK"' EXIT

log "Despliegue de DB-Shield · commit $COMMIT"

# ---------------------------------------------------------------- 1. paquete
log "Recibiendo paquete..."
head -c "$MAX_UPLOAD" | tar -xz -C "$WORK" --no-same-owner || fail "El paquete recibido no es un .tar.gz válido."
[ -f "$WORK/backend.jar" ] || fail "Falta backend.jar en el paquete."
[ "$(head -c 2 "$WORK/backend.jar")" = "PK" ] || fail "backend.jar no es un archivo JAR válido."
[ -f "$WORK/frontend/index.html" ] || fail "Falta frontend/index.html en el paquete."
log "Paquete OK: backend.jar $(du -h "$WORK/backend.jar" | cut -f1), frontend $(find "$WORK/frontend" -type f | wc -l) archivos."

# ---------------------------------------------------------------- 2. respaldo
log "Respaldando en $BACKUP ..."
mkdir -p "$BACKUP"
docker exec dbshield-internal-db-1 sh -c 'pg_dump -U "$POSTGRES_USER" -d dbshield -Fc' > "$BACKUP/dbshield.dump"
cp -p "$RELEASE_DIR/backend-live.jar" "$BACKUP/backend-live.jar"
tar -czf "$BACKUP/frontend-live.tgz" -C "$RELEASE_DIR" frontend-live
log "Respaldo OK: base $(du -h "$BACKUP/dbshield.dump" | cut -f1)."

health() { docker inspect -f '{{.State.Health.Status}}' dbshield-backend-1 2>/dev/null || echo missing; }
wait_healthy() {
  local waited=0 status
  while [ "$waited" -lt "$HEALTH_TIMEOUT" ]; do
    status=$(health)
    [ "$status" = healthy ] && return 0
    [ "$status" = unhealthy ] && return 1
    sleep 5; waited=$((waited + 5))
  done
  return 1
}
recreate_backend() { $COMPOSE up -d --force-recreate --no-deps backend >/dev/null 2>&1; }

# ---------------------------------------------------------------- 3. reemplazo
log "Publicando backend y frontend..."
cp "$WORK/backend.jar" "$RELEASE_DIR/backend-live.jar.new"
mv -f "$RELEASE_DIR/backend-live.jar.new" "$RELEASE_DIR/backend-live.jar"
cp -a "$WORK/frontend/." "$RELEASE_DIR/frontend-live/"

log "Recreando backend (aplica migraciones Flyway pendientes)..."
recreate_backend
if ! wait_healthy; then
  echo "::error::El backend no quedó healthy. Últimas líneas del log:"
  $COMPOSE logs --tail=40 backend 2>&1 | grep -viE 'password|secret|token' || true
  log "REVIRTIENDO a la versión anterior..."
  cp "$BACKUP/backend-live.jar" "$RELEASE_DIR/backend-live.jar.new"
  mv -f "$RELEASE_DIR/backend-live.jar.new" "$RELEASE_DIR/backend-live.jar"
  rm -rf "$RELEASE_DIR/frontend-live" && tar -xzf "$BACKUP/frontend-live.tgz" -C "$RELEASE_DIR"
  recreate_backend
  wait_healthy && log "Versión anterior restaurada y sana." || log "ATENCIÓN: la versión anterior tampoco quedó healthy."
  $COMPOSE exec -T frontend nginx -s reload >/dev/null 2>&1 || true
  fail "Despliegue de $COMMIT revertido. La base no se restauró: respaldo en $BACKUP/dbshield.dump"
fi

# ---------------------------------------------------------------- 4. nginx y verificación
$COMPOSE exec -T frontend nginx -t >/dev/null 2>&1 && $COMPOSE exec -T frontend nginx -s reload >/dev/null 2>&1
log "Nginx recargado."
code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 15 https://db-shield.lat/ || true)
api=$(curl -s -o /dev/null -w '%{http_code}' --max-time 15 https://db-shield.lat/api/v1/auth/google/config || true)
log "Verificación pública: sitio=$code api=$api"

echo "$COMMIT" > /opt/dbshield/DEPLOYED_COMMIT
echo "$STAMP $COMMIT ok sitio=$code api=$api" >> /opt/dbshield/deploys.log

# ---------------------------------------------------------------- 5. limpieza
ls -1dt "$BACKUP_ROOT"/*/ 2>/dev/null | tail -n +$((KEEP_BACKUPS + 1)) | xargs -r rm -rf
log "Contenedores:"
$COMPOSE ps --format '  {{.Name}}  {{.Status}}'
log "Despliegue de $COMMIT completado."
