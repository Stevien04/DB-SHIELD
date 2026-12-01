#!/bin/bash
# Compila libdbshield_ffi.so (núcleo Rust) para linux-x86-64 dentro de Docker y la deja en
# native/, desde donde Maven la empaqueta en el jar. Luego: mvn package
set -euo pipefail
cd "$(dirname "$0")"
RS=$(cd ../../dbshield-rs && pwd)
docker run --rm -v "$RS":/src -v dbshield-cargo:/src/target -v dbshield-cargo-home:/usr/local/cargo/registry \
  -v "$PWD/native":/out -w /src rust:1.91-bookworm bash -c '
    apt-get update -qq && apt-get install -y -qq --no-install-recommends libclang-dev >/dev/null
    cargo test --release -p dbshield-core -p dbshield-ffi
    cargo build --release -p dbshield-ffi
    cp target/release/libdbshield_ffi.so /out/
    chown '"$(id -u):$(id -g)"' /out/libdbshield_ffi.so'
ls -l native/libdbshield_ffi.so
