-- Jira: asignar tickets a una persona (para que reciba la notificación) y tickets por fallas operativas.
ALTER TABLE sistema.jira_config
  ADD COLUMN eventos_fallas BOOLEAN NOT NULL DEFAULT TRUE,
  ADD COLUMN asignado_correo VARCHAR(200),
  ADD COLUMN asignado_id VARCHAR(128),
  ADD COLUMN asignado_nombre VARCHAR(200);
ALTER TABLE sistema.jira_tickets DROP CONSTRAINT jira_tickets_tipo_check;
ALTER TABLE sistema.jira_tickets ADD CONSTRAINT jira_tickets_tipo_check CHECK (tipo IN ('ATAQUE','CUARENTENA','PRUEBA','FALLA'));
