//! Una conexión de cliente a través del agente.
//!
//! El agente reenvía la autenticación sin guardar contraseñas y, tras autenticar,
//! revisa cada `Query` y `Parse` con `dbshield-core`. Si la consulta se bloquea,
//! **ningún byte del SQL rechazado llega a PostgreSQL**: se envía en su lugar una
//! sentencia inválida fija para que el servidor responda con un error real
//! (ErrorResponse, ReadyForQuery y aborto de transacción) y ese error se reescribe
//! con el nombre de la regla. Es el mismo diseño del proxy Python.

use crate::events::Decision;
use crate::protocol::{self, error, error_payload, packet, read_frame};
use crate::routes::Route;
use crate::Shared;
use dbshield_core::{context_from_comment, AppContext, Engine, Rule};
use std::io;
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt, WriteHalf};
use tokio::net::TcpStream;
use tokio::sync::{Mutex as AsyncMutex, Notify};
use tokio::time::timeout;
use tokio_rustls::rustls::pki_types::ServerName;

const MAX_CLIENTS: usize = 100;
const REPLACEMENT_SQL: &[u8] = b"DBSHIELD BLOCKED POLICY";

trait Io: AsyncRead + AsyncWrite + Unpin + Send {}
impl<T: AsyncRead + AsyncWrite + Unpin + Send> Io for T {}

/// Libera el cupo del cliente aunque la tarea se cancele (por ejemplo, al quitar una ruta).
pub(crate) struct ClientSlot(Arc<Shared>);
impl ClientSlot {
    /// Reserva un cupo (máximo 100 clientes entre todos los motores).
    pub(crate) fn acquire(shared: &Arc<Shared>) -> Option<Self> {
        if shared.metrics.active_clients.fetch_add(1, Ordering::SeqCst) >= MAX_CLIENTS {
            shared.metrics.active_clients.fetch_sub(1, Ordering::SeqCst);
            return None;
        }
        Some(ClientSlot(shared.clone()))
    }
}
impl Drop for ClientSlot {
    fn drop(&mut self) {
        self.0.metrics.active_clients.fetch_sub(1, Ordering::SeqCst);
    }
}

#[derive(Default)]
struct State {
    authenticated: bool,
    pending: Option<u8>,
    response_error: bool,
    reason: Option<Rule>,
}

pub async fn serve(client: TcpStream, route: Option<Arc<Route>>, shared: Arc<Shared>) {
    let Some(_slot) = ClientSlot::acquire(&shared) else { return };
    let _ = client.set_nodelay(true);
    let peer = client.peer_addr().map(|a| a.ip().to_string()).unwrap_or_else(|_| "unknown".into());
    let _ = run(client, route, shared, peer).await;
}

async fn run(client: TcpStream, route: Option<Arc<Route>>, shared: Arc<Shared>, peer: String) -> io::Result<()> {
    let (mut client_read, client_write) = client.into_split();
    let client_write = Arc::new(AsyncMutex::new(client_write));

    // ---- Inicio: SSLRequest se rechaza con 'N' (el TLS externo llega por túnel SSH) ----
    let (length, startup, username, database) = loop {
        let length = timeout(Duration::from_secs(15), client_read.read_u32()).await??;
        if !(8..=65_536).contains(&length) {
            return Err(invalid("inicio inválido"));
        }
        let mut startup = vec![0; (length - 4) as usize];
        timeout(Duration::from_secs(15), client_read.read_exact(&mut startup)).await??;
        let code = u32::from_be_bytes([startup[0], startup[1], startup[2], startup[3]]);
        if code == protocol::SSL_REQUEST || code == protocol::GSSENC_REQUEST {
            client_write.lock().await.write_all(b"N").await?;
            continue;
        }
        // CancelRequest no se reenvía: impide cancelar sesiones ajenas desde fuera.
        if code != protocol::PROTOCOL_V3 {
            return Err(invalid("protocolo no admitido"));
        }
        let params = protocol::startup_params(&startup[4..]);
        let get = |key: &[u8]| params.iter().find(|(k, _)| k == key).map(|(_, v)| v.clone());
        let username = String::from_utf8(get(b"user").unwrap_or_default()).map_err(|_| invalid("usuario"))?;
        let database = String::from_utf8(get(b"database").or_else(|| get(b"user")).unwrap_or_default())
            .map_err(|_| invalid("base"))?;
        let encoding = String::from_utf8_lossy(&get(b"client_encoding").unwrap_or(b"UTF8".to_vec()))
            .to_uppercase()
            .replace('-', "");
        let has = |key: &[u8]| get(key).is_some_and(|v| !v.is_empty());
        if !(encoding == "UTF8" || encoding == "UNICODE") || has(b"options") || has(b"replication") {
            client_write.lock().await.write_all(&error("INICIO_NO_PERMITIDO")).await?;
            return Ok(());
        }
        break (length, startup, username, database);
    };

    if let Some(route) = &route {
        if database != route.database || username != route.user {
            client_write.lock().await.write_all(&error("USUARIO_O_BASE_NO_CORRESPONDE")).await?;
            return Ok(());
        }
    }

    // ---- Conexión al motor (en DBaaS, siempre con TLS verificado) ----
    let (host, port) = match &route {
        Some(r) => (r.target_host.clone(), r.target_port),
        None => (shared.upstream_host.clone(), shared.upstream_port),
    };
    let mut tcp = timeout(Duration::from_secs(5), TcpStream::connect((host.as_str(), port))).await??;
    let _ = tcp.set_nodelay(true);
    let upstream: Box<dyn Io> = match &route {
        None => Box::new(tcp),
        Some(route) => {
            tcp.write_all(&[0, 0, 0, 8]).await?;
            tcp.write_all(&protocol::SSL_REQUEST.to_be_bytes()).await?;
            if timeout(Duration::from_secs(5), tcp.read_u8()).await?? != b'S' {
                client_write.lock().await.write_all(&error("PROVEEDOR_NO_ADMITE_SSL")).await?;
                return Ok(());
            }
            let name = ServerName::try_from(host.clone()).map_err(|_| invalid("nombre de servidor"))?;
            match timeout(Duration::from_secs(10), route.tls.connect(name, tcp)).await? {
                Ok(tls) => Box::new(tls),
                Err(_) => {
                    client_write.lock().await.write_all(&error("CERTIFICADO_SSL_PROVEEDOR_NO_VERIFICADO")).await?;
                    return Ok(());
                }
            }
        }
    };
    let (mut upstream_read, mut upstream_write) = tokio::io::split(upstream);
    upstream_write.write_all(&length.to_be_bytes()).await?;
    upstream_write.write_all(&startup).await?;
    upstream_write.flush().await?;

    let state = Arc::new(Mutex::new(State::default()));
    let response = Arc::new(Notify::new());

    // ---- Respuestas del motor → cliente ----
    let relay = {
        let state = state.clone();
        let response = response.clone();
        let client_write = client_write.clone();
        let is_route = route.is_some();
        tokio::spawn(async move {
            let result: io::Result<()> = async {
                loop {
                    let (kind, mut payload) = read_frame(&mut upstream_read).await?;
                    if kind == b'R' && payload.len() >= 4 && payload[..4] == [0, 0, 0, 0] {
                        lock(&state).authenticated = true;
                    }
                    if is_route && kind == b'R' && payload.len() >= 4 && payload[..4] == 10u32.to_be_bytes() {
                        // El cliente llega por SSH sin TLS PostgreSQL local; el binding TLS del
                        // proveedor no existe de ese lado. Se anuncia solo SCRAM sin -PLUS.
                        let mechanisms: Vec<&[u8]> = payload[4..]
                            .split(|b| *b == 0)
                            .filter(|m| !m.is_empty() && *m != b"SCRAM-SHA-256-PLUS")
                            .collect();
                        if mechanisms.is_empty() {
                            return Err(invalid("autenticación requiere binding TLS extremo a extremo"));
                        }
                        let mut rewritten = 10u32.to_be_bytes().to_vec();
                        rewritten.extend_from_slice(&mechanisms.join(&0u8));
                        rewritten.extend_from_slice(b"\0\0");
                        payload = rewritten;
                    }
                    let done = {
                        let mut s = lock(&state);
                        if kind == b'E' {
                            s.response_error = true;
                            if let Some(rule) = s.reason {
                                payload = error_payload(rule.code());
                            }
                        }
                        let complete = matches!(
                            (s.pending, kind),
                            (Some(b'Q'), b'Z') | (Some(b'P'), b'1') | (Some(b'P'), b'E') | (Some(b'S'), b'Z')
                        );
                        if complete {
                            s.pending = None;
                        }
                        complete
                    };
                    client_write.lock().await.write_all(&packet(kind, &payload)).await?;
                    if done {
                        response.notify_one();
                    }
                }
            }
            .await;
            response.notify_one();
            let _ = client_write.lock().await.shutdown().await;
            result
        })
    };

    // ---- Cliente → motor, con inspección ----
    let mut session_context = AppContext::default();
    let mut extended_failed = false;
    let result: io::Result<()> = async {
        loop {
            let (kind, payload) = read_frame(&mut client_read).await?;
            if kind == b'X' {
                upstream_write.write_all(&packet(kind, &payload)).await?;
                break;
            }
            let authenticated = lock(&state).authenticated;
            if !authenticated {
                if kind != b'p' {
                    return Err(invalid("mensaje antes de autenticación"));
                }
            } else if extended_failed && kind != b'S' {
                continue;
            } else if !b"QPBDECSH".contains(&kind) {
                client_write.lock().await.write_all(&error("PROTOCOLO_NO_PERMITIDO")).await?;
                break;
            }

            if authenticated && (kind == b'Q' || kind == b'P') {
                // Sentencia sustituta: inválida a propósito, sin ningún byte del SQL original.
                let (sql, replacement) = if kind == b'Q' {
                    if payload.last() != Some(&0) {
                        return Err(invalid("consulta inválida"));
                    }
                    (&payload[..payload.len() - 1], [REPLACEMENT_SQL, b"\0"].concat())
                } else {
                    let (name, sql, rest) = protocol::split_parse(&payload).ok_or_else(|| invalid("parse"))?;
                    (sql, [name, b"\0", REPLACEMENT_SQL, b"\0", rest].concat())
                };
                let sql = std::str::from_utf8(sql).map_err(|_| invalid("consulta no UTF-8"))?;
                let inspection = shared.metrics.cache.inspect(sql, Engine::Postgres);
                if !inspection.blocked() {
                    session_context = session_context.merged(&inspection.settings);
                }
                let context = session_context.merged(&context_from_comment(sql));
                let forwarded = if inspection.blocked() { replacement } else { payload.clone() };

                // Contar y persistir antes de reenviar: si la auditoría falla, no se reenvía nada.
                shared.metrics.inspect(inspection.rule);
                let log = shared.events.clone();
                let decision_route = route.as_ref().map(|r| r.id);
                let (database, username, origin) = (database.clone(), username.clone(), peer.clone());
                let rule = inspection.rule;
                tokio::task::spawn_blocking(move || {
                    log.record(&Decision {
                        engine: Engine::Postgres.name(),
                        database: &database,
                        username: &username,
                        origin: &origin,
                        rule,
                        connection_id: decision_route,
                        context: &context,
                    })
                })
                .await
                .map_err(|_| io::Error::other("auditoría"))??;

                {
                    let mut s = lock(&state);
                    s.reason = inspection.rule;
                    s.response_error = false;
                    s.pending = Some(kind);
                }
                upstream_write.write_all(&packet(kind, &forwarded)).await?;
                // ParseComplete puede quedar en el búfer del servidor hasta un Flush.
                if kind == b'P' {
                    upstream_write.write_all(&packet(b'H', b"")).await?;
                }
                upstream_write.flush().await?;
                response.notified().await;
                if relay.is_finished() {
                    break;
                }
                let mut s = lock(&state);
                if kind == b'P' {
                    extended_failed = s.response_error;
                }
                s.reason = None;
                continue;
            }

            if authenticated && kind == b'S' {
                lock(&state).pending = Some(kind);
                send(&mut upstream_write, kind, &payload).await?;
                response.notified().await;
                if relay.is_finished() {
                    break;
                }
                extended_failed = false;
                lock(&state).reason = None;
                continue;
            }
            send(&mut upstream_write, kind, &payload).await?;
        }
        Ok(())
    }
    .await;

    relay.abort();
    let _ = upstream_write.shutdown().await;
    let _ = client_write.lock().await.shutdown().await;
    result
}

async fn send(writer: &mut WriteHalf<Box<dyn Io>>, kind: u8, payload: &[u8]) -> io::Result<()> {
    writer.write_all(&packet(kind, payload)).await?;
    writer.flush().await
}

fn lock(state: &Mutex<State>) -> std::sync::MutexGuard<'_, State> {
    state.lock().unwrap_or_else(|e| e.into_inner())
}

fn invalid(message: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, message.to_string())
}
