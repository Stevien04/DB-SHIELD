//! Entrada interna de logs del proveedor. Solo el backend la usa (red Docker, puerto sin
//! publicar) y se autentica con el token de `provider-logs.token`, que el agente crea en
//! la carpeta de eventos compartida.
//!
//! ```text
//! POST /provider-logs?connection=7&engine=postgresql&format=postgres
//! Authorization: Bearer <token>
//! Content-Length: ...
//!
//! <líneas del log, o el JSON de CloudWatch / Azure / Cloud Logging>
//! ```
//! Respuesta: `{"lines":..,"statements":..,"findings":..,"repeated":..}`. El cuerpo se
//! analiza en memoria y se descarta; no se escribe en disco.

use crate::provider_logs::{scan, Format, ScanConfig};
use crate::Shared;
use dbshield_core::Engine;
use serde_json::json;
use std::fs;
use std::io;
use std::os::unix::fs::PermissionsExt;
use std::path::Path;
use std::sync::Arc;
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};

const MAX_BODY: usize = 8 * 1024 * 1024;
const MAX_HEADER: usize = 16 * 1024;
pub const TOKEN_FILE: &str = "provider-logs.token";

/// Lee el token o lo crea (aleatorio, 0640: lo lee el backend del mismo grupo).
pub fn token(dir: &Path) -> io::Result<String> {
    let path = dir.join(TOKEN_FILE);
    if let Ok(existing) = fs::read_to_string(&path) {
        let existing = existing.trim().to_string();
        if existing.len() >= 32 {
            return Ok(existing);
        }
    }
    let token = format!("{}{}", uuid::Uuid::new_v4().simple(), uuid::Uuid::new_v4().simple());
    let temp = dir.join(format!("{TOKEN_FILE}.tmp"));
    fs::write(&temp, &token)?;
    fs::set_permissions(&temp, fs::Permissions::from_mode(0o640))?;
    fs::rename(temp, path)?;
    Ok(token)
}

pub async fn serve(listener: TcpListener, shared: Arc<Shared>, token: String) {
    let token = Arc::new(token);
    let config = Arc::new(ScanConfig::from_env());
    loop {
        let Ok((stream, _)) = listener.accept().await else { continue };
        let (shared, token, config) = (shared.clone(), token.clone(), config.clone());
        tokio::spawn(async move {
            let _ = tokio::time::timeout(Duration::from_secs(30), handle(stream, shared, token, config)).await;
        });
    }
}

async fn handle(mut stream: TcpStream, shared: Arc<Shared>, token: Arc<String>, config: Arc<ScanConfig>) -> io::Result<()> {
    let (status, body) = match read_request(&mut stream).await {
        Ok(request) => process(request, shared, &token, config).await,
        Err(message) => ("400 Bad Request", json!({ "error": message })),
    };
    let body = body.to_string();
    let response = format!(
        "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
        body.len()
    );
    stream.write_all(response.as_bytes()).await
}

struct Request {
    method: String,
    path: String,
    query: Vec<(String, String)>,
    authorization: String,
    body: Vec<u8>,
}

async fn read_request(stream: &mut TcpStream) -> Result<Request, &'static str> {
    let mut buffer = Vec::with_capacity(4096);
    let header_end = loop {
        let mut chunk = [0u8; 4096];
        let n = stream.read(&mut chunk).await.map_err(|_| "lectura")?;
        if n == 0 {
            return Err("conexión cerrada");
        }
        buffer.extend_from_slice(&chunk[..n]);
        if let Some(end) = buffer.windows(4).position(|w| w == b"\r\n\r\n") {
            break end;
        }
        if buffer.len() > MAX_HEADER {
            return Err("cabeceras demasiado grandes");
        }
    };
    let head = std::str::from_utf8(&buffer[..header_end]).map_err(|_| "cabeceras inválidas")?;
    let mut lines = head.split("\r\n");
    let mut first = lines.next().unwrap_or("").split_whitespace();
    let (method, target) = (first.next().unwrap_or("").to_string(), first.next().unwrap_or(""));
    let (path, query) = target.split_once('?').unwrap_or((target, ""));
    let mut length = None;
    let mut authorization = String::new();
    for line in lines {
        let Some((name, value)) = line.split_once(':') else { continue };
        match name.trim().to_ascii_lowercase().as_str() {
            "content-length" => length = value.trim().parse::<usize>().ok(),
            "authorization" => authorization = value.trim().to_string(),
            "transfer-encoding" => return Err("solo se acepta Content-Length"),
            _ => {}
        }
    }
    let length = length.ok_or("falta Content-Length")?;
    if length > MAX_BODY {
        return Err("lote demasiado grande (máximo 8 MiB)");
    }
    let mut body = buffer[header_end + 4..].to_vec();
    if body.len() > length {
        return Err("cuerpo más largo que Content-Length");
    }
    body.resize(length, 0);
    let already = buffer.len() - header_end - 4;
    stream.read_exact(&mut body[already..]).await.map_err(|_| "cuerpo incompleto")?;
    let query = query
        .split('&')
        .filter_map(|pair| pair.split_once('='))
        .map(|(k, v)| (k.to_string(), v.to_string()))
        .collect();
    Ok(Request { method, path: path.to_string(), query, authorization, body })
}

/// Comparación en tiempo constante.
fn same(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

async fn process(request: Request, shared: Arc<Shared>, token: &str, config: Arc<ScanConfig>) -> (&'static str, serde_json::Value) {
    if request.method != "POST" || request.path != "/provider-logs" {
        return ("404 Not Found", json!({ "error": "ruta desconocida" }));
    }
    let presented = request.authorization.strip_prefix("Bearer ").unwrap_or("");
    if !same(presented.as_bytes(), token.as_bytes()) {
        return ("401 Unauthorized", json!({ "error": "token inválido" }));
    }
    let param = |name: &str| request.query.iter().find(|(k, _)| k == name).map(|(_, v)| v.as_str());
    let engine = match param("engine").unwrap_or("postgresql") {
        "postgresql" => Engine::Postgres,
        "mysql" => Engine::MySql,
        "mariadb" => Engine::MariaDb,
        _ => return ("400 Bad Request", json!({ "error": "motor desconocido" })),
    };
    let default_format = if engine == Engine::Postgres { "postgres" } else { "mysql-general" };
    let Some(format) = Format::parse(param("format").unwrap_or(default_format)) else {
        return ("400 Bad Request", json!({ "error": "formato desconocido" }));
    };
    let connection = param("connection").and_then(|c| c.parse::<i64>().ok());
    let Ok(text) = String::from_utf8(request.body) else {
        return ("400 Bad Request", json!({ "error": "el log debe ser UTF-8" }));
    };
    let result = tokio::task::spawn_blocking(move || {
        let result = scan(&text, format, engine, &config, &shared.metrics.cache);
        drop(text);
        for finding in &result.findings {
            shared.events.record_provider_finding(engine.name(), connection, finding)?;
        }
        Ok::<_, io::Error>(result)
    })
    .await;
    match result {
        Ok(Ok(result)) => (
            "200 OK",
            json!({
                "lines": result.lines,
                "statements": result.statements,
                "findings": result.findings.len(),
                "repeated": result.repeated,
                "rules": result.findings.iter().map(|f| f.rule.as_str()).collect::<Vec<_>>(),
            }),
        ),
        _ => ("500 Internal Server Error", json!({ "error": "no se pudieron registrar los hallazgos" })),
    }
}
