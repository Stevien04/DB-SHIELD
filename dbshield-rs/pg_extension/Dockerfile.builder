# Entorno de compilación de la extensión: PostgreSQL 16 (Debian) + Rust + cargo-pgrx.
FROM postgres:16-bookworm
RUN apt-get update && apt-get install -y --no-install-recommends \
      build-essential pkg-config libclang-dev clang postgresql-server-dev-16 ca-certificates git \
    && rm -rf /var/lib/apt/lists/*
COPY --from=rust:1.99-bookworm /usr/local/cargo /usr/local/cargo
COPY --from=rust:1.99-bookworm /usr/local/rustup /usr/local/rustup
ENV CARGO_HOME=/usr/local/cargo RUSTUP_HOME=/usr/local/rustup PATH=/usr/local/cargo/bin:$PATH
RUN cargo install cargo-pgrx --version 0.20.1 --locked \
    && cargo pgrx init --pg16 /usr/lib/postgresql/16/bin/pg_config
