//! Lee una consulta por línea en stdin e imprime la regla (o OK). Útil para comparar
//! con la política Python: `cargo run -p dbshield-core --example inspect < consultas.txt`
use std::io::BufRead;
fn main() {
    let engine = match std::env::args().nth(1).as_deref() {
        Some("mysql") => dbshield_core::Engine::MySql,
        Some("sqlite") => dbshield_core::Engine::Sqlite,
        _ => dbshield_core::Engine::Postgres,
    };
    for line in std::io::stdin().lock().lines().map_while(Result::ok) {
        let rule = dbshield_core::inspect(&line, engine).rule;
        println!("{}", rule.map(|r| r.code()).unwrap_or("OK"));
    }
}
