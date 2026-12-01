-- DB-Shield 2.0: protección dentro del motor del usuario.
-- Un "agente" puede ser el agente de red (AGENTE) o DB-Shield instalado dentro del motor:
-- la extensión de PostgreSQL (POSTGRES_EXT) o el plugin de MySQL (MYSQL_PLUGIN). Los del
-- motor protegen exactamente una base y solo envían eventos y latido.
ALTER TABLE sistema.agentes_cliente ADD COLUMN tipo VARCHAR(20) NOT NULL DEFAULT 'AGENTE';
ALTER TABLE sistema.agentes_cliente ADD CONSTRAINT agentes_cliente_tipo_chk CHECK (tipo IN ('AGENTE', 'POSTGRES_EXT', 'MYSQL_PLUGIN'));
