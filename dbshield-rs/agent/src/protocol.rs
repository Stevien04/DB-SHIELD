//! Mensajes del protocolo PostgreSQL v3 que usa el agente.

use std::io;
use tokio::io::{AsyncRead, AsyncReadExt};

/// Tamaño máximo de un mensaje (4 MiB), igual que el proxy Python.
pub const MAX_PACKET: u32 = 4 * 1024 * 1024;
pub const PROTOCOL_V3: u32 = 196_608;
pub const SSL_REQUEST: u32 = 80_877_103;
pub const GSSENC_REQUEST: u32 = 80_877_104;

pub fn packet(kind: u8, payload: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(payload.len() + 5);
    out.push(kind);
    out.extend_from_slice(&((payload.len() as u32) + 4).to_be_bytes());
    out.extend_from_slice(payload);
    out
}

/// ErrorResponse con SQLSTATE 42501 (privilegio insuficiente) y el nombre de la regla.
pub fn error_payload(rule: &str) -> Vec<u8> {
    let message = format!("DB-Shield bloqueó la consulta. Regla: {rule}");
    let mut out = b"SERROR\0VERROR\0C42501\0M".to_vec();
    out.extend_from_slice(message.as_bytes());
    out.extend_from_slice(b"\0\0");
    out
}

pub fn error(rule: &str) -> Vec<u8> {
    packet(b'E', &error_payload(rule))
}

pub async fn read_frame<R: AsyncRead + Unpin>(reader: &mut R) -> io::Result<(u8, Vec<u8>)> {
    let kind = reader.read_u8().await?;
    let length = reader.read_u32().await?;
    if !(4..=MAX_PACKET).contains(&length) {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "tamaño inválido"));
    }
    let mut payload = vec![0; (length - 4) as usize];
    reader.read_exact(&mut payload).await?;
    Ok((kind, payload))
}

/// Separa los parámetros de un StartupMessage (`clave\0valor\0...\0`).
pub fn startup_params(body: &[u8]) -> Vec<(Vec<u8>, Vec<u8>)> {
    let mut end = body.len();
    while end > 0 && body[end - 1] == 0 {
        end -= 1;
    }
    let parts: Vec<&[u8]> = body[..end].split(|b| *b == 0).collect();
    parts.chunks(2).filter(|c| c.len() == 2).map(|c| (c[0].to_vec(), c[1].to_vec())).collect()
}

/// Divide un mensaje Parse en (nombre, sql, resto con los tipos).
pub fn split_parse(payload: &[u8]) -> Option<(&[u8], &[u8], &[u8])> {
    let first = payload.iter().position(|b| *b == 0)?;
    let rest = &payload[first + 1..];
    let second = rest.iter().position(|b| *b == 0)?;
    Some((&payload[..first], &rest[..second], &rest[second + 1..]))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_split_roundtrip() {
        let payload = b"stmt\0SELECT 1\0\0\0";
        let (name, sql, rest) = split_parse(payload).unwrap();
        assert_eq!(name, b"stmt");
        assert_eq!(sql, b"SELECT 1");
        assert_eq!(rest, b"\0\0");
    }

    #[test]
    fn startup_parsing() {
        let params = startup_params(b"user\0ana\0database\0ventas\0\0");
        assert_eq!(params, vec![(b"user".to_vec(), b"ana".to_vec()), (b"database".to_vec(), b"ventas".to_vec())]);
    }

    #[test]
    fn error_packet_has_rule() {
        let packet = error("TAUTOLOGIA_OR");
        assert_eq!(packet[0], b'E');
        assert!(String::from_utf8_lossy(&packet).contains("TAUTOLOGIA_OR"));
        assert!(String::from_utf8_lossy(&packet).contains("C42501"));
    }
}
