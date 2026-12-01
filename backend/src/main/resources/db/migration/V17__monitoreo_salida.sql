-- DB-Shield 2.0: monitoreo de salida de la extensión dbshield (qué operación, sobre qué
-- tablas, cuántas filas y cuánto tardó). Nulos en los eventos del agente y del proxy Python.
ALTER TABLE proxy_history_events ADD COLUMN operation VARCHAR(16);
ALTER TABLE proxy_history_events ADD COLUMN table_names VARCHAR(512);
ALTER TABLE proxy_history_events ADD COLUMN row_count BIGINT;
ALTER TABLE proxy_history_events ADD COLUMN duration_ms DOUBLE PRECISION;
