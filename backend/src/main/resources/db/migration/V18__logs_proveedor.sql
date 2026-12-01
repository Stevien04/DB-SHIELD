-- DB-Shield 2.0, paso 9: detección por logs del proveedor.
-- Claves de logs: solo envían logs de una base; nunca ejecutan SQL ni leen datos.
ALTER TABLE sistema.claves_api DROP CONSTRAINT claves_api_alcance_chk;
ALTER TABLE sistema.claves_api ADD CONSTRAINT claves_api_alcance_chk CHECK (
    (alcance = 'CONSULTAS' AND conexion_id IS NOT NULL) OR
    (alcance = 'REPORTES' AND conexion_id IS NULL AND permite_escritura = FALSE) OR
    (alcance = 'LOGS' AND conexion_id IS NOT NULL AND permite_escritura = FALSE)
);
-- De dónde salió el evento: nulo = agente o extensión; 'provider-log' = logs del proveedor.
ALTER TABLE proxy_history_events ADD COLUMN source VARCHAR(32);
