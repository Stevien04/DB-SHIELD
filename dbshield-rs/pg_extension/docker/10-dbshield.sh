#!/bin/bash
# Primera inicialización: instala las funciones de ayuda de DB-Shield en la base principal
# y en template1 (así las bases nuevas ya las traen). La protección en sí funciona desde
# el arranque gracias a shared_preload_libraries.
set -euo pipefail
for db in template1 "$POSTGRES_DB"; do
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$db" -c 'CREATE EXTENSION IF NOT EXISTS dbshield;'
done
