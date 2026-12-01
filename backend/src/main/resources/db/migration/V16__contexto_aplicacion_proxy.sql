-- DB-Shield 2.0: el agente Rust registra el motor y el contexto que declara la aplicación
-- del cliente (SET dbshield.usuario_app / dbshield.ip_cliente o comentario del SDK).
-- Son datos declarados por la aplicación: no reemplazan a database_user ni a origin.
ALTER TABLE proxy_history_events ADD COLUMN engine VARCHAR(32);
ALTER TABLE proxy_history_events ADD COLUMN app_user VARCHAR(256);
ALTER TABLE proxy_history_events ADD COLUMN client_ip VARCHAR(64);
ALTER TABLE proxy_history_events ADD COLUMN app_route VARCHAR(256);
