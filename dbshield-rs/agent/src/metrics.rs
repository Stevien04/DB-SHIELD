//! Métricas Prometheus del agente. Mismos nombres que el proxy Python, así que los
//! paneles de Grafana y las alertas existentes siguen funcionando sin cambios.
//! Solo contadores agregados: nunca SQL, identidades, IP ni nombres de bases.

use dbshield_core::{DecisionCache, Rule};
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::TcpListener;

pub struct Metrics {
    pub allowed: AtomicU64,
    pub blocked: AtomicU64,
    per_rule: [AtomicU64; 10],
    pub active_clients: AtomicUsize,
    pub active_routes: AtomicUsize,
    started_at: f64,
    /// Caché de decisiones compartida por todas las sesiones (PostgreSQL y MySQL).
    pub cache: Arc<DecisionCache>,
}

impl Metrics {
    pub fn new(cache: Arc<DecisionCache>) -> Self {
        let started_at = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_secs_f64();
        Metrics {
            allowed: AtomicU64::new(0),
            blocked: AtomicU64::new(0),
            per_rule: Default::default(),
            active_clients: AtomicUsize::new(0),
            active_routes: AtomicUsize::new(0),
            started_at,
            cache,
        }
    }

    pub fn inspect(&self, rule: Option<Rule>) {
        match rule {
            None => self.allowed.fetch_add(1, Ordering::Relaxed),
            Some(rule) => {
                let index = Rule::ALL.iter().position(|r| *r == rule).unwrap_or(0);
                self.per_rule[index].fetch_add(1, Ordering::Relaxed);
                self.blocked.fetch_add(1, Ordering::Relaxed)
            }
        };
    }

    pub fn render(&self) -> String {
        let mut out = String::new();
        out.push_str("# HELP dbshield_proxy_queries_total Consultas SQL inspeccionadas por resultado de politica.\n");
        out.push_str("# TYPE dbshield_proxy_queries_total counter\n");
        out.push_str(&format!("dbshield_proxy_queries_total{{decision=\"allowed\"}} {}\n", self.allowed.load(Ordering::Relaxed)));
        out.push_str(&format!("dbshield_proxy_queries_total{{decision=\"blocked\"}} {}\n", self.blocked.load(Ordering::Relaxed)));
        out.push_str("# HELP dbshield_proxy_blocked_queries_total Consultas rechazadas por regla de seguridad.\n");
        out.push_str("# TYPE dbshield_proxy_blocked_queries_total counter\n");
        for (index, rule) in Rule::ALL.iter().enumerate() {
            out.push_str(&format!(
                "dbshield_proxy_blocked_queries_total{{rule=\"{}\"}} {}\n",
                rule.code(),
                self.per_rule[index].load(Ordering::Relaxed)
            ));
        }
        out.push_str("dbshield_proxy_blocked_queries_total{rule=\"OTRA\"} 0\n");
        out.push_str("# HELP dbshield_proxy_active_clients Clientes conectados al proxy.\n");
        out.push_str("# TYPE dbshield_proxy_active_clients gauge\n");
        out.push_str(&format!("dbshield_proxy_active_clients {}\n", self.active_clients.load(Ordering::Relaxed)));
        out.push_str("# HELP dbshield_proxy_active_routes Rutas externas activas.\n");
        out.push_str("# TYPE dbshield_proxy_active_routes gauge\n");
        out.push_str(&format!("dbshield_proxy_active_routes {}\n", self.active_routes.load(Ordering::Relaxed)));
        let cache = self.cache.stats();
        out.push_str("# HELP dbshield_proxy_decision_cache_total Consultas resueltas con la caché de decisiones (hit) o con el analizador (miss).\n");
        out.push_str("# TYPE dbshield_proxy_decision_cache_total counter\n");
        out.push_str(&format!("dbshield_proxy_decision_cache_total{{result=\"hit\"}} {}\n", cache.hits));
        out.push_str(&format!("dbshield_proxy_decision_cache_total{{result=\"miss\"}} {}\n", cache.misses));
        out.push_str("# HELP dbshield_proxy_decision_cache_entries Decisiones guardadas (solo la decisión, nunca el SQL).\n");
        out.push_str("# TYPE dbshield_proxy_decision_cache_entries gauge\n");
        out.push_str(&format!("dbshield_proxy_decision_cache_entries {}\n", cache.entries));
        out.push_str("# HELP dbshield_proxy_process_start_time_seconds Inicio del proceso proxy (Unix).\n");
        out.push_str("# TYPE dbshield_proxy_process_start_time_seconds gauge\n");
        out.push_str(&format!("dbshield_proxy_process_start_time_seconds {:.3}\n", self.started_at));
        out.push_str("# HELP dbshield_proxy_info Implementacion del agente.\n");
        out.push_str("# TYPE dbshield_proxy_info gauge\n");
        out.push_str(&format!(
            "dbshield_proxy_info{{agent=\"rust\",version=\"{}\",engines=\"postgresql,mysql,mariadb\"}} 1\n",
            env!("CARGO_PKG_VERSION")
        ));
        out
    }
}

/// `GET /metrics`. Exponer solo en la red Docker, sin publicar el puerto en el host.
pub async fn serve(listener: TcpListener, metrics: Arc<Metrics>) {
    loop {
        let Ok((stream, _)) = listener.accept().await else { continue };
        let metrics = metrics.clone();
        tokio::spawn(async move {
            let mut stream = BufReader::new(stream);
            let mut line = String::new();
            let read = tokio::time::timeout(Duration::from_secs(3), stream.read_line(&mut line)).await;
            let parts: Vec<&str> = line.split_whitespace().collect();
            let (status, content_type, body) = match read {
                Ok(Ok(_)) if parts.len() == 3 && line.len() <= 1024 => {
                    if parts[0] == "GET" && parts[1] == "/metrics" {
                        ("200 OK", "text/plain; version=0.0.4; charset=utf-8", metrics.render())
                    } else {
                        ("404 Not Found", "text/plain", "Not found\n".to_string())
                    }
                }
                _ => ("400 Bad Request", "text/plain", "Bad request\n".to_string()),
            };
            let response = format!(
                "HTTP/1.1 {status}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                body.len()
            );
            let _ = stream.get_mut().write_all(response.as_bytes()).await;
        });
    }
}
