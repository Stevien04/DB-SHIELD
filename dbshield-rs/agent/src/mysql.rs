//! Agente para MySQL y MariaDB (mismo protocolo de cliente/servidor).
//!
//! - **Autenticación**: se reenvía sin tocar la contraseña (`mysql_native_password`,
//!   `caching_sha2_password`, `ed25519` de MariaDB...). El agente nunca la ve en claro.
//! - **Comandos**: `COM_QUERY` y `COM_STMT_PREPARE` se revisan con `dbshield-core`
//!   (dialecto MySQL). Si la consulta incumple una regla, **el agente responde con un ERR y
//!   no reenvía nada**: el SQL rechazado nunca llega al motor.
//! - **TLS**: hacia el cliente no se ofrece (como en PostgreSQL, el TLS externo va por túnel
//!   SSH); hacia una base en la nube (ruta) siempre se usa TLS verificado.

use crate::events::Decision;
use crate::routes::Route;
use crate::session::ClientSlot;
use crate::Shared;
use dbshield_core::{context_from_comment, AppContext, Engine, Rule};
use std::io;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::sync::Mutex as AsyncMutex;
use tokio::time::timeout;
use tokio_rustls::rustls::pki_types::ServerName;

const MAX_PAYLOAD: usize = 0xFF_FFFF;

// Capacidades del protocolo.
const CLIENT_CONNECT_WITH_DB: u32 = 0x0000_0008;
const CLIENT_SSL: u32 = 0x0000_0800;
const CLIENT_SECURE_CONNECTION: u32 = 0x0000_8000;
const CLIENT_PLUGIN_AUTH_LENENC: u32 = 0x0020_0000;
/// Con esta capacidad COM_QUERY lleva atributos antes del SQL: se desactiva para revisar el texto exacto.
const CLIENT_QUERY_ATTRIBUTES: u32 = 0x0800_0000;

// Comandos.
const COM_QUIT: u8 = 0x01;
const COM_INIT_DB: u8 = 0x02;
const COM_QUERY: u8 = 0x03;
const COM_STMT_PREPARE: u8 = 0x16;
/// Comandos que no llevan SQL y se reenvían tal cual.
const PASSTHROUGH: &[u8] = &[
    0x04, // FIELD_LIST
    0x09, // STATISTICS
    0x0e, // PING
    0x17, // STMT_EXECUTE (de una sentencia ya revisada en PREPARE)
    0x18, // STMT_SEND_LONG_DATA
    0x19, // STMT_CLOSE
    0x1a, // STMT_RESET
    0x1b, // SET_OPTION
    0x1f, // RESET_CONNECTION
];

trait Io: AsyncRead + AsyncWrite + Unpin + Send {}
impl<T: AsyncRead + AsyncWrite + Unpin + Send> Io for T {}

pub async fn read_packet<R: AsyncRead + Unpin>(reader: &mut R) -> io::Result<(u8, Vec<u8>)> {
    let mut header = [0u8; 4];
    reader.read_exact(&mut header).await?;
    let length = u32::from_le_bytes([header[0], header[1], header[2], 0]) as usize;
    let mut payload = vec![0; length];
    reader.read_exact(&mut payload).await?;
    Ok((header[3], payload))
}

pub fn packet(seq: u8, payload: &[u8]) -> Vec<u8> {
    let length = payload.len() as u32;
    let mut out = Vec::with_capacity(payload.len() + 4);
    out.extend_from_slice(&length.to_le_bytes()[..3]);
    out.push(seq);
    out.extend_from_slice(payload);
    out
}

/// ERR_Packet (protocolo 4.1): código 1227 (acceso denegado), SQLSTATE 42000.
pub fn error(seq: u8, rule: &str) -> Vec<u8> {
    let mut payload = vec![0xFF];
    payload.extend_from_slice(&1227u16.to_le_bytes());
    payload.extend_from_slice(b"#42000");
    payload.extend_from_slice(format!("DB-Shield bloqueó la consulta. Regla: {rule}").as_bytes());
    packet(seq, &payload)
}

/// Saludo del servidor (HandshakeV10): versión y posiciones de las capacidades.
struct Greeting {
    version: String,
    lower: usize,
    upper: Option<usize>,
}

fn parse_greeting(payload: &[u8]) -> Option<Greeting> {
    if payload.first() != Some(&10) {
        return None;
    }
    let end = payload[1..].iter().position(|b| *b == 0)? + 1;
    let version = String::from_utf8_lossy(&payload[1..end]).into_owned();
    // versión\0, thread id (4), auth data 1 (8), relleno (1) → capacidades bajas (2)
    let lower = end + 1 + 4 + 8 + 1;
    if payload.len() < lower + 2 {
        return None;
    }
    // charset (1), estado (2) → capacidades altas (2)
    let upper = lower + 2 + 1 + 2;
    Some(Greeting { version, lower, upper: (payload.len() >= upper + 2).then_some(upper) })
}

fn capabilities(payload: &[u8], greeting: &Greeting) -> u32 {
    let low = u16::from_le_bytes([payload[greeting.lower], payload[greeting.lower + 1]]) as u32;
    let high = greeting.upper.map(|u| u16::from_le_bytes([payload[u], payload[u + 1]]) as u32).unwrap_or(0);
    low | (high << 16)
}

fn set_capabilities(payload: &mut [u8], greeting: &Greeting, caps: u32) {
    payload[greeting.lower..greeting.lower + 2].copy_from_slice(&(caps as u16).to_le_bytes());
    if let Some(u) = greeting.upper {
        payload[u..u + 2].copy_from_slice(&((caps >> 16) as u16).to_le_bytes());
    }
}

/// Usuario y base de HandshakeResponse41.
fn parse_response(payload: &[u8]) -> Option<(u32, String, String)> {
    if payload.len() < 32 {
        return None;
    }
    let caps = u32::from_le_bytes([payload[0], payload[1], payload[2], payload[3]]);
    let mut pos = 32;
    let end = payload[pos..].iter().position(|b| *b == 0)? + pos;
    let user = String::from_utf8_lossy(&payload[pos..end]).into_owned();
    pos = end + 1;
    // Respuesta de autenticación: lenenc, 1 byte de largo, o terminada en NUL.
    if caps & CLIENT_PLUGIN_AUTH_LENENC != 0 {
        let (len, size) = lenenc(&payload[pos..])?;
        pos += size + len;
    } else if caps & CLIENT_SECURE_CONNECTION != 0 {
        pos += 1 + *payload.get(pos)? as usize;
    } else {
        pos += payload[pos..].iter().position(|b| *b == 0)? + 1;
    }
    let mut database = String::new();
    if caps & CLIENT_CONNECT_WITH_DB != 0 && pos < payload.len() {
        let end = payload[pos..].iter().position(|b| *b == 0).map(|e| e + pos).unwrap_or(payload.len());
        database = String::from_utf8_lossy(&payload[pos..end]).into_owned();
    }
    Some((caps, user, database))
}

fn lenenc(data: &[u8]) -> Option<(usize, usize)> {
    match *data.first()? {
        n @ 0..=0xfa => Some((n as usize, 1)),
        0xfc => Some((u16::from_le_bytes([*data.get(1)?, *data.get(2)?]) as usize, 3)),
        0xfd => Some((u32::from_le_bytes([*data.get(1)?, *data.get(2)?, *data.get(3)?, 0]) as usize, 4)),
        _ => None,
    }
}

pub async fn serve(client: TcpStream, route: Option<Arc<Route>>, shared: Arc<Shared>) {
    let Some(_slot) = ClientSlot::acquire(&shared) else { return };
    let _ = client.set_nodelay(true);
    let peer = client.peer_addr().map(|a| a.ip().to_string()).unwrap_or_else(|_| "unknown".into());
    let _ = run(client, route, shared, peer).await;
}

async fn run(client: TcpStream, route: Option<Arc<Route>>, shared: Arc<Shared>, peer: String) -> io::Result<()> {
    let (host, port) = match &route {
        Some(r) => (r.target_host.clone(), r.target_port),
        None => shared.mysql_upstream.clone().ok_or_else(|| invalid("sin destino MySQL"))?,
    };
    let (mut client_read, mut client_write) = client.into_split();
    let mut tcp = timeout(Duration::from_secs(5), TcpStream::connect((host.as_str(), port))).await??;
    let _ = tcp.set_nodelay(true);

    // ---- 1. Saludo del servidor: se quita SSL (hacia el cliente) y los atributos de consulta ----
    let (seq, mut greeting) = timeout(Duration::from_secs(10), read_packet(&mut tcp)).await??;
    if greeting.first() == Some(&0xFF) {
        client_write.write_all(&packet(seq, &greeting)).await?;
        return Ok(());
    }
    let layout = parse_greeting(&greeting).ok_or_else(|| invalid("saludo MySQL no admitido"))?;
    let engine = if layout.version.to_lowercase().contains("mariadb") { Engine::MariaDb } else { Engine::MySql };
    let server_caps = capabilities(&greeting, &layout);
    if route.is_some() && server_caps & CLIENT_SSL == 0 {
        client_write.write_all(&error(seq + 1, "PROVEEDOR_NO_ADMITE_SSL")).await?;
        return Ok(());
    }
    set_capabilities(&mut greeting, &layout, server_caps & !CLIENT_SSL & !CLIENT_QUERY_ATTRIBUTES);
    client_write.write_all(&packet(seq, &greeting)).await?;

    // ---- 2. Respuesta del cliente: usuario y base ----
    let (seq, mut response) = timeout(Duration::from_secs(15), read_packet(&mut client_read)).await??;
    let (caps, username, mut database) = parse_response(&response).ok_or_else(|| invalid("respuesta de inicio"))?;
    if caps & CLIENT_SSL != 0 {
        // No se anunció SSL: un cliente que lo pide igual no puede seguir sin cifrado.
        client_write.write_all(&error(seq + 1, "TLS_NO_DISPONIBLE_USE_TUNEL_SSH")).await?;
        return Ok(());
    }
    // Lo que se ocultó en el saludo tampoco puede quedar activo en la respuesta: si el cliente
    // marca CLIENT_QUERY_ATTRIBUTES, MySQL esperaría atributos antes del SQL de cada COM_QUERY.
    let caps = caps & !CLIENT_QUERY_ATTRIBUTES;
    response[..4].copy_from_slice(&caps.to_le_bytes());
    if let Some(route) = &route {
        if username != route.user || (!database.is_empty() && database != route.database) {
            client_write.write_all(&error(seq + 1, "USUARIO_O_BASE_NO_CORRESPONDE")).await?;
            return Ok(());
        }
    }

    // ---- 3. Hacia la nube: SSLRequest + TLS verificado, desplazando la numeración en 1 ----
    let (mut upstream, shift): (Box<dyn Io>, u8) = if let Some(route) = &route {
        let mut ssl_request = response[..32].to_vec();
        ssl_request[..4].copy_from_slice(&(caps | CLIENT_SSL).to_le_bytes());
        tcp.write_all(&packet(seq, &ssl_request)).await?;
        tcp.flush().await?;
        let name = ServerName::try_from(host.clone()).map_err(|_| invalid("nombre de servidor"))?;
        match timeout(Duration::from_secs(10), route.tls.connect(name, tcp)).await? {
            Ok(tls) => {
                response[..4].copy_from_slice(&(caps | CLIENT_SSL).to_le_bytes());
                (Box::new(tls), 1)
            }
            Err(_) => {
                client_write.write_all(&error(seq + 1, "CERTIFICADO_SSL_PROVEEDOR_NO_VERIFICADO")).await?;
                return Ok(());
            }
        }
    } else {
        (Box::new(tcp), 0)
    };
    upstream.write_all(&packet(seq.wrapping_add(shift), &response)).await?;
    upstream.flush().await?;

    // ---- 4. Autenticación: se reenvía tal cual hasta OK (0x00) o ERR (0xFF) ----
    loop {
        let (seq, payload) = timeout(Duration::from_secs(30), read_packet(&mut upstream)).await??;
        client_write.write_all(&packet(seq.wrapping_sub(shift), &payload)).await?;
        match payload.first() {
            Some(0x00) => break,
            Some(0xFF) => return Ok(()),
            // fast_auth_success: el servidor envía OK enseguida, sin esperar al cliente.
            Some(0x01) if payload.len() == 2 && payload[1] == 0x03 => continue,
            _ => {
                let (seq, payload) = timeout(Duration::from_secs(30), read_packet(&mut client_read)).await??;
                upstream.write_all(&packet(seq.wrapping_add(shift), &payload)).await?;
                upstream.flush().await?;
            }
        }
    }

    // ---- 5. Fase de comandos ----
    let (mut upstream_read, mut upstream_write) = tokio::io::split(upstream);
    let client_write = Arc::new(AsyncMutex::new(client_write));
    let closed = Arc::new(AtomicBool::new(false));
    let relay = {
        let client_write = client_write.clone();
        let closed = closed.clone();
        tokio::spawn(async move {
            // Respuestas del servidor → cliente, paquete a paquete (sin mezclar con los ERR del agente).
            while let Ok((seq, payload)) = read_packet(&mut upstream_read).await {
                if client_write.lock().await.write_all(&packet(seq, &payload)).await.is_err() {
                    break;
                }
            }
            closed.store(true, Ordering::SeqCst);
            let _ = client_write.lock().await.shutdown().await;
        })
    };

    let mut session_context = AppContext::default();
    let result: io::Result<()> = async {
        loop {
            let (seq, payload) = read_packet(&mut client_read).await?;
            if closed.load(Ordering::SeqCst) {
                break;
            }
            let Some(&command) = payload.first() else { return Err(invalid("paquete vacío")) };
            if payload.len() >= MAX_PAYLOAD {
                // Un comando de 16 MiB o más continúa en otro paquete: nunca es una consulta legítima aquí.
                client_write.lock().await.write_all(&error(seq + 1, Rule::ConsultaDemasiadoGrande.code())).await?;
                break;
            }
            match command {
                COM_QUIT => {
                    upstream_write.write_all(&packet(seq, &payload)).await?;
                    break;
                }
                COM_QUERY | COM_STMT_PREPARE => {
                    let sql = String::from_utf8_lossy(&payload[1..]).into_owned();
                    let inspection = shared.metrics.cache.inspect(&sql, engine);
                    if !inspection.blocked() {
                        session_context = session_context.merged(&inspection.settings);
                    }
                    let context = session_context.merged(&context_from_comment(&sql));
                    shared.metrics.inspect(inspection.rule);
                    record(&shared, engine, &database, &username, &peer, inspection.rule, &route, context).await?;
                    match inspection.rule {
                        Some(rule) => client_write.lock().await.write_all(&error(seq + 1, rule.code())).await?,
                        None => send(&mut upstream_write, seq, &payload).await?,
                    }
                }
                COM_INIT_DB => {
                    let target = String::from_utf8_lossy(&payload[1..]).into_owned();
                    if route.as_ref().is_some_and(|r| r.database != target) {
                        client_write.lock().await.write_all(&error(seq + 1, "USUARIO_O_BASE_NO_CORRESPONDE")).await?;
                        continue;
                    }
                    database = target;
                    send(&mut upstream_write, seq, &payload).await?;
                }
                c if PASSTHROUGH.contains(&c) => send(&mut upstream_write, seq, &payload).await?,
                // CHANGE_USER, replicación (BINLOG_DUMP, REGISTER_SLAVE), KILL, SHUTDOWN...
                _ => {
                    client_write.lock().await.write_all(&error(seq + 1, "PROTOCOLO_NO_PERMITIDO")).await?;
                    break;
                }
            }
        }
        Ok(())
    }
    .await;
    relay.abort();
    let _ = upstream_write.shutdown().await;
    let _ = client_write.lock().await.shutdown().await;
    result
}

async fn send<W: AsyncWrite + Unpin>(writer: &mut W, seq: u8, payload: &[u8]) -> io::Result<()> {
    writer.write_all(&packet(seq, payload)).await?;
    writer.flush().await
}

#[allow(clippy::too_many_arguments)]
async fn record(
    shared: &Arc<Shared>,
    engine: Engine,
    database: &str,
    username: &str,
    origin: &str,
    rule: Option<Rule>,
    route: &Option<Arc<Route>>,
    context: AppContext,
) -> io::Result<()> {
    let log = shared.events.clone();
    let (database, username, origin) = (database.to_string(), username.to_string(), origin.to_string());
    let connection_id = route.as_ref().map(|r| r.id);
    tokio::task::spawn_blocking(move || {
        log.record(&Decision {
            engine: engine.name(),
            database: &database,
            username: &username,
            origin: &origin,
            rule,
            connection_id,
            context: &context,
        })
    })
    .await
    .map_err(|_| io::Error::other("auditoría"))?
}

fn invalid(message: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, message.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn greeting_layout_and_ssl_strip() {
        // protocolo 10, "8.0.36\0", thread id, auth1, relleno, caps bajas 0xffff, charset, estado, caps altas 0x0fff
        let mut g = vec![10];
        g.extend_from_slice(b"8.0.36\0");
        g.extend_from_slice(&[1, 0, 0, 0]);
        g.extend_from_slice(&[0; 8]);
        g.push(0);
        g.extend_from_slice(&0xffffu16.to_le_bytes());
        g.push(255);
        g.extend_from_slice(&[2, 0]);
        g.extend_from_slice(&0x0fffu16.to_le_bytes());
        let layout = parse_greeting(&g).unwrap();
        assert_eq!(layout.version, "8.0.36");
        let caps = capabilities(&g, &layout);
        assert!(caps & CLIENT_SSL != 0 && caps & CLIENT_QUERY_ATTRIBUTES != 0);
        set_capabilities(&mut g, &layout, caps & !CLIENT_SSL & !CLIENT_QUERY_ATTRIBUTES);
        let caps = capabilities(&g, &layout);
        assert!(caps & CLIENT_SSL == 0 && caps & CLIENT_QUERY_ATTRIBUTES == 0);
    }

    #[test]
    fn handshake_response_user_and_db() {
        let caps = CLIENT_SECURE_CONNECTION | CLIENT_CONNECT_WITH_DB | 0x200; // PROTOCOL_41
        let mut r = caps.to_le_bytes().to_vec();
        r.extend_from_slice(&[0; 4]);
        r.push(45);
        r.extend_from_slice(&[0; 23]);
        r.extend_from_slice(b"app\0");
        r.push(3);
        r.extend_from_slice(&[9, 9, 9]);
        r.extend_from_slice(b"ventas\0");
        let (_, user, db) = parse_response(&r).unwrap();
        assert_eq!((user.as_str(), db.as_str()), ("app", "ventas"));
    }

    #[test]
    fn error_packet_format() {
        let p = error(1, "TAUTOLOGIA_OR");
        assert_eq!(p[3], 1);
        assert_eq!(p[4], 0xFF);
        assert!(String::from_utf8_lossy(&p).contains("#42000DB-Shield"));
    }
}
