-- Claves de solo lectura para herramientas de análisis (Power BI).
-- Una clave de REPORTES pertenece al usuario, no a una conexión, y nunca ejecuta SQL.
ALTER TABLE sistema.claves_api ADD COLUMN alcance VARCHAR(20) NOT NULL DEFAULT 'CONSULTAS';
ALTER TABLE sistema.claves_api ALTER COLUMN conexion_id DROP NOT NULL;
ALTER TABLE sistema.claves_api ADD CONSTRAINT claves_api_alcance_chk CHECK (
    (alcance = 'CONSULTAS' AND conexion_id IS NOT NULL) OR
    (alcance = 'REPORTES' AND conexion_id IS NULL AND permite_escritura = FALSE)
);
