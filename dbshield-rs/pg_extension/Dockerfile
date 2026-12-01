# PostgreSQL 16 con la extensión DB-Shield. Contexto de construcción: dbshield-rs/
#   docker build -f pg_extension/Dockerfile -t dbshield-postgres:16 .
FROM postgres:16-bookworm AS build
RUN apt-get update && apt-get install -y --no-install-recommends \
      build-essential pkg-config libclang-dev clang postgresql-server-dev-16 ca-certificates \
    && rm -rf /var/lib/apt/lists/*
COPY --from=rust:1.99-bookworm /usr/local/cargo /usr/local/cargo
COPY --from=rust:1.99-bookworm /usr/local/rustup /usr/local/rustup
ENV CARGO_HOME=/usr/local/cargo RUSTUP_HOME=/usr/local/rustup PATH=/usr/local/cargo/bin:$PATH
RUN cargo install cargo-pgrx --version 0.20.1 --locked \
    && cargo pgrx init --pg16 /usr/lib/postgresql/16/bin/pg_config
WORKDIR /src
# El núcleo hereda edición y versión del workspace: se copia con sus miembros.
COPY Cargo.toml Cargo.lock ./
COPY core core
COPY agent agent
COPY ffi ffi
COPY uplink uplink
COPY mysql_plugin mysql_plugin
COPY pg_extension pg_extension
WORKDIR /src/pg_extension
RUN cargo pgrx package --pg-config /usr/lib/postgresql/16/bin/pg_config --out-dir /out

FROM postgres:16-bookworm
COPY --from=build /out/ /
COPY pg_extension/docker/10-dbshield.sh /docker-entrypoint-initdb.d/10-dbshield.sh
# La extensión se carga al arrancar; los eventos van a la carpeta compartida con el backend.
CMD ["postgres", "-c", "shared_preload_libraries=dbshield", "-c", "dbshield.events_dir=/events"]
