#!/bin/bash
# Arma los paquetes que el panel ofrece en /descargas:
#   dbshield-pg{15,16,17}-linux-x86_64.tar.gz  (extensión PostgreSQL)
#   dbshield-mysql8-linux-x86_64.tar.gz        (plugin MySQL 8.0 / 8.4)
#   dbshield-agent-2.0.0.tar.gz                (imagen del agente para la nube del usuario)
#   dbshield-agente-docker-compose.yml
# Uso: ./package.sh [carpeta de salida]   (por defecto ./dist-descargas)
set -euo pipefail
cd "$(dirname "$0")"
OUT=$(mkdir -p "${1:-dist-descargas}" && cd "${1:-dist-descargas}" && pwd)
for PG in 15 16 17; do
  echo "== PostgreSQL $PG"
  docker build -q --build-arg PG=$PG -f pg_extension/Dockerfile.package -t dbshield-pgpkg:$PG . >/dev/null
  c=$(docker create dbshield-pgpkg:$PG)
  rm -rf "$OUT/pg$PG" && mkdir -p "$OUT/pg$PG"
  docker cp "$c:/out/." "$OUT/pg$PG/" && docker rm "$c" >/dev/null
  tar -czf "$OUT/dbshield-pg$PG-linux-x86_64.tar.gz" -C "$OUT/pg$PG" usr && rm -rf "$OUT/pg$PG"
done
echo "== MySQL"
docker run --rm -v "$PWD":/src -v dbshield-cargo:/src/target -v dbshield-cargo-home:/usr/local/cargo/registry -w /src \
  rust:1.91-bookworm bash -c 'cargo build --release -p dbshield-mysql >/dev/null 2>&1 && cp target/release/libdbshield_mysql.so /tmp/dbshield.so && cat /tmp/dbshield.so' > "$OUT/dbshield.so"
cp mysql_plugin/dbshield.cnf.example "$OUT/dbshield.cnf.example"
tar -czf "$OUT/dbshield-mysql8-linux-x86_64.tar.gz" -C "$OUT" dbshield.so dbshield.cnf.example && rm "$OUT/dbshield.so" "$OUT/dbshield.cnf.example"
echo "== Agente"
docker build -q -t dbshield-agent:2.0.0 . >/dev/null
docker save dbshield-agent:2.0.0 | gzip > "$OUT/dbshield-agent-2.0.0.tar.gz"
cp ../deploy/customer-agent/docker-compose.yml "$OUT/dbshield-agente-docker-compose.yml"
(cd "$OUT" && sha256sum *.tar.gz *.yml > SHA256SUMS)
ls -la "$OUT"
