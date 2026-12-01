//! Contexto que declara la aplicación del cliente: usuario final, IP real y ruta.
//!
//! Dos formas, ambas opcionales:
//! - `SET dbshield.usuario_app = 'maria@empresa.com'` (dura toda la sesión)
//! - `/* dbshield: usuario='maria@empresa.com', ip='190.45.1.2', ruta='/buscar' */ SELECT ...`
//!   (solo para esa consulta; es lo que añade el SDK)
//!
//! La aplicación es quien declara estos datos, así que DB-Shield los muestra como
//! "declarados por la aplicación": no sustituyen al usuario de base de datos ni a la
//! IP de la conexión, que se registran siempre.

const MAX_VALUE: usize = 256;

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct AppContext {
    pub app_user: Option<String>,
    pub client_ip: Option<String>,
    pub route: Option<String>,
}

impl AppContext {
    pub fn is_empty(&self) -> bool {
        self.app_user.is_none() && self.client_ip.is_none() && self.route.is_none()
    }

    /// Superpone `other` sobre `self` (los valores de `other` ganan).
    pub fn merged(&self, other: &AppContext) -> AppContext {
        AppContext {
            app_user: other.app_user.clone().or_else(|| self.app_user.clone()),
            client_ip: other.client_ip.clone().or_else(|| self.client_ip.clone()),
            route: other.route.clone().or_else(|| self.route.clone()),
        }
    }

    /// Aplica `SET dbshield.<clave> = valor` (o `SET @dbshield_<clave>` en MySQL).
    pub(crate) fn apply_setting(&mut self, name: &str, value: &str) {
        let name = name.to_lowercase();
        let key = name
            .strip_prefix("dbshield.")
            .or_else(|| name.strip_prefix("@dbshield_"))
            .or_else(|| name.strip_prefix("dbshield_"));
        if let Some(key) = key {
            self.set(key, value);
        }
    }

    fn set(&mut self, key: &str, value: &str) {
        let Some(value) = clean(value) else { return };
        match key {
            "usuario_app" | "usuario" | "user" => self.app_user = Some(value),
            "ip_cliente" | "ip" => {
                if value.parse::<std::net::IpAddr>().is_ok() {
                    self.client_ip = Some(value)
                }
            }
            "ruta" | "route" => self.route = Some(value),
            _ => {}
        }
    }
}

/// Lee el primer comentario `/* dbshield: clave='valor', ... */` de la consulta.
pub fn context_from_comment(sql: &str) -> AppContext {
    let mut context = AppContext::default();
    let Some(start) = sql.find("/*") else { return context };
    let rest = &sql[start + 2..];
    let Some(end) = rest.find("*/") else { return context };
    let body = rest[..end].trim();
    let Some(pairs) = body.strip_prefix("dbshield:") else { return context };

    let mut chars = pairs.chars().peekable();
    loop {
        while chars.peek().is_some_and(|c| c.is_whitespace() || *c == ',') {
            chars.next();
        }
        let key: String = std::iter::from_fn(|| chars.next_if(|c| c.is_ascii_alphanumeric() || *c == '_')).collect();
        if key.is_empty() {
            break;
        }
        while chars.peek().is_some_and(|c| c.is_whitespace()) {
            chars.next();
        }
        if chars.next() != Some('=') {
            break;
        }
        while chars.peek().is_some_and(|c| c.is_whitespace()) {
            chars.next();
        }
        if chars.next() != Some('\'') {
            break;
        }
        let mut value = String::new();
        loop {
            match chars.next() {
                Some('\'') if chars.peek() == Some(&'\'') => {
                    chars.next();
                    value.push('\'');
                }
                Some('\'') | None => break,
                Some(c) => value.push(c),
            }
        }
        context.set(&key.to_lowercase(), &value);
    }
    context
}

fn clean(value: &str) -> Option<String> {
    let value: String = value.chars().filter(|c| !c.is_control()).take(MAX_VALUE).collect();
    let value = value.trim().to_string();
    (!value.is_empty()).then_some(value)
}
