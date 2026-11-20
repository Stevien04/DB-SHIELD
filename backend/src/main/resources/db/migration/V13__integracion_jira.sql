-- Integración con Jira Cloud: cada usuario conecta su propio sitio y proyecto.
-- Los ataques bloqueados por el proxy y los registros en cuarentena se convierten en tickets.
CREATE TABLE sistema.jira_config (
 propietario VARCHAR(100) PRIMARY KEY REFERENCES public.users(username) ON DELETE CASCADE,
 sitio VARCHAR(200) NOT NULL,
 correo VARCHAR(200) NOT NULL,
 token_cifrado TEXT NOT NULL,
 proyecto VARCHAR(20) NOT NULL,
 tipo_issue_id VARCHAR(30) NOT NULL,
 tipo_issue_nombre VARCHAR(100) NOT NULL,
 activo BOOLEAN NOT NULL DEFAULT TRUE,
 eventos_ataques BOOLEAN NOT NULL DEFAULT TRUE,
 eventos_cuarentena BOOLEAN NOT NULL DEFAULT TRUE,
 ultimo_evento TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 ultimo_ok TIMESTAMPTZ,
 ultimo_error VARCHAR(500),
 creado TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 actualizado TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CONSTRAINT jira_config_sitio_chk CHECK (sitio ~ '^https://[a-z0-9][a-z0-9-]*\.atlassian\.net$'),
 CONSTRAINT jira_config_proyecto_chk CHECK (proyecto ~ '^[A-Z][A-Z0-9_]{1,9}$')
);

CREATE TABLE sistema.jira_tickets (
 id BIGSERIAL PRIMARY KEY,
 propietario VARCHAR(100) NOT NULL REFERENCES public.users(username) ON DELETE CASCADE,
 clave_jira VARCHAR(40) NOT NULL,
 tipo VARCHAR(20) NOT NULL CHECK (tipo IN ('ATAQUE','CUARENTENA','PRUEBA')),
 agrupacion VARCHAR(400) NOT NULL,
 titulo VARCHAR(255) NOT NULL,
 repeticiones INT NOT NULL DEFAULT 1,
 estado VARCHAR(10) NOT NULL DEFAULT 'ABIERTO' CHECK (estado IN ('ABIERTO','CERRADO')),
 motivo_cierre VARCHAR(30),
 creado TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 actualizado TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX jira_tickets_agrupacion_idx ON sistema.jira_tickets(propietario, agrupacion, estado);
