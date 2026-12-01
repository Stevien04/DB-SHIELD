# Agente DB-Shield 2.0 (Rust). Reemplaza la imagen de sql-proxy (Python).
FROM rust:1.91-bookworm AS build
RUN apt-get update && apt-get install -y --no-install-recommends libclang-dev && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY Cargo.toml Cargo.lock ./
COPY core core
COPY agent agent
COPY ffi ffi
COPY uplink uplink
COPY mysql_plugin mysql_plugin
RUN cargo test --release --workspace && cargo build --release -p dbshield-agent

FROM debian:bookworm-slim
COPY --from=build /src/target/release/dbshield-agent /usr/local/bin/dbshield-agent
RUN mkdir /events && chown 65532:65532 /events
USER 65532:65532
EXPOSE 5432 3306 9102 9103 15432-15463
CMD ["dbshield-agent"]
