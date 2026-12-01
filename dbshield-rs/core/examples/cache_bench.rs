//! Mide cuánto ahorra la caché de decisiones con una carga repetitiva (como una aplicación
//! real, que repite las mismas consultas preparadas con distinto contexto).
//! `cargo run --release -p dbshield-core --example cache_bench`
use dbshield_core::{inspect, DecisionCache, Engine};
use std::time::Instant;

fn main() {
    let templates = [
        "SELECT id, nombre, saldo FROM clientes WHERE id = $1",
        "SELECT p.id, p.total FROM pedidos p JOIN clientes c ON c.id = p.cliente_id WHERE c.id = $1 ORDER BY p.fecha DESC LIMIT 20",
        "UPDATE clientes SET saldo = saldo - $1 WHERE id = $2",
        "INSERT INTO pedidos (cliente_id, total) VALUES ($1, $2)",
    ];
    let queries: Vec<String> = (0..200_000)
        .map(|i| format!("/* dbshield: usuario='u{}@empresa.com', ip='10.0.0.{}', ruta='/r' */ {}", i % 500, i % 250, templates[i % 4]))
        .collect();
    let start = Instant::now();
    for q in &queries {
        std::hint::black_box(inspect(q, Engine::Postgres));
    }
    let plain = start.elapsed();
    let cache = DecisionCache::new(10_000);
    let start = Instant::now();
    for q in &queries {
        std::hint::black_box(cache.inspect(q, Engine::Postgres));
    }
    let cached = start.elapsed();
    let per = |d: std::time::Duration| d.as_nanos() as f64 / queries.len() as f64 / 1000.0;
    println!("sin caché: {:.2} µs por consulta", per(plain));
    println!("con caché: {:.2} µs por consulta ({:.0}x)", per(cached), plain.as_secs_f64() / cached.as_secs_f64());
    println!("{:?}", cache.stats());
}
