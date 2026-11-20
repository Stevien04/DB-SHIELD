-- Notificaciones personalizadas por Telegram: un único bot oficial para todos los usuarios.
-- Cada usuario vincula su propio chat con un código temporal de un solo uso.
-- No se guardan tokens ni códigos en texto plano (solo el hash SHA-256 del código).

-- Chat de Telegram verificado de cada usuario (1 usuario = 1 chat; 1 chat = 1 usuario).
CREATE TABLE sistema.telegram_vinculos (
 usuario VARCHAR(100) PRIMARY KEY REFERENCES public.users(username) ON DELETE CASCADE,
 chat_id VARCHAR(32) NOT NULL,
 telegram_usuario VARCHAR(64),
 alertas_personales BOOLEAN NOT NULL DEFAULT TRUE,
 alertas_bases BOOLEAN NOT NULL DEFAULT TRUE,
 vinculado TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CONSTRAINT telegram_vinculos_chat_uq UNIQUE (chat_id),
 CONSTRAINT telegram_vinculos_chat_chk CHECK (chat_id ~ '^-?[0-9]{1,20}$')
);

-- Códigos temporales de vinculación (enlace profundo t.me/<bot>?start=<código>).
CREATE TABLE sistema.telegram_codigos (
 codigo_hash CHAR(64) PRIMARY KEY,
 usuario VARCHAR(100) NOT NULL REFERENCES public.users(username) ON DELETE CASCADE,
 expira TIMESTAMPTZ NOT NULL,
 usado TIMESTAMPTZ,
 creado TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX telegram_codigos_usuario_idx ON sistema.telegram_codigos(usuario);

-- Responsables adicionales de una base. El propietario de la conexión ya es responsable implícito.
CREATE TABLE sistema.responsables_conexion (
 conexion_id BIGINT NOT NULL REFERENCES sistema.conexiones_bases_datos(id) ON DELETE CASCADE,
 usuario VARCHAR(100) NOT NULL REFERENCES public.users(username) ON DELETE CASCADE,
 asignado_por VARCHAR(100),
 creado TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY (conexion_id, usuario)
);
CREATE INDEX responsables_conexion_usuario_idx ON sistema.responsables_conexion(usuario);

-- Historial de notificaciones enviadas por cualquier canal.
-- destinatario NULL = chat administrativo global (TELEGRAM_CHAT_ID).
CREATE TABLE sistema.notificaciones_historial (
 id BIGSERIAL PRIMARY KEY,
 evento_id VARCHAR(120) NOT NULL,
 tipo VARCHAR(40) NOT NULL,
 gravedad VARCHAR(10) NOT NULL CHECK (gravedad IN ('INFO','WARNING','CRITICAL')),
 canal VARCHAR(20) NOT NULL DEFAULT 'TELEGRAM',
 destino VARCHAR(10) NOT NULL CHECK (destino IN ('USUARIO','ADMIN')),
 destinatario VARCHAR(100) REFERENCES public.users(username) ON DELETE SET NULL,
 conexion_id BIGINT REFERENCES sistema.conexiones_bases_datos(id) ON DELETE SET NULL,
 estado VARCHAR(10) NOT NULL DEFAULT 'PENDIENTE' CHECK (estado IN ('PENDIENTE','ENVIADA','FALLIDA')),
 error VARCHAR(300),
 creado TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 actualizado TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX notificaciones_historial_creado_idx ON sistema.notificaciones_historial(creado DESC);
CREATE INDEX notificaciones_historial_destinatario_idx ON sistema.notificaciones_historial(destinatario, creado DESC);
CREATE INDEX notificaciones_historial_evento_idx ON sistema.notificaciones_historial(evento_id);

-- Reversión manual (Flyway Community no ejecuta migraciones "undo"):
-- DROP TABLE sistema.notificaciones_historial;
-- DROP TABLE sistema.responsables_conexion;
-- DROP TABLE sistema.telegram_codigos;
-- DROP TABLE sistema.telegram_vinculos;
