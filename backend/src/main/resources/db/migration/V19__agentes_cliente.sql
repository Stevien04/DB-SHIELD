-- DB-Shield 2.0, paso 10: agentes instalados en la nube del cliente.
-- El agente se autentica con una clave (solo se guarda su huella) y solo puede reportar
-- las conexiones que tiene asignadas.
CREATE TABLE sistema.agentes_cliente (
    id BIGSERIAL PRIMARY KEY,
    propietario VARCHAR(100) NOT NULL REFERENCES public.users(username),
    nombre VARCHAR(100) NOT NULL,
    huella CHAR(64) NOT NULL UNIQUE,
    prefijo VARCHAR(16) NOT NULL,
    activo BOOLEAN NOT NULL DEFAULT TRUE,
    creado TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ultimo_latido TIMESTAMPTZ,
    version VARCHAR(32),
    estado TEXT,
    alerta_caida BOOLEAN NOT NULL DEFAULT FALSE
);
ALTER TABLE sistema.conexiones_bases_datos ADD COLUMN agente_id BIGINT REFERENCES sistema.agentes_cliente(id) ON DELETE SET NULL;
ALTER TABLE sistema.conexiones_bases_datos ADD COLUMN puerto_agente INTEGER;
CREATE UNIQUE INDEX conexiones_agente_puerto_uq ON sistema.conexiones_bases_datos(agente_id, puerto_agente) WHERE agente_id IS NOT NULL;
