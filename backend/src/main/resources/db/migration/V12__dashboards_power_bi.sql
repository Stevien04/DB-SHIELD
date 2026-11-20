-- Informes de Power BI que cada usuario publica en su propia cuenta y muestra dentro de DB-Shield.
-- Solo se guarda el enlace de inserción segura (reportEmbed); el informe y sus datos viven en Power BI.
CREATE TABLE sistema.dashboards_power_bi (
 id BIGSERIAL PRIMARY KEY,
 propietario VARCHAR(100) NOT NULL REFERENCES public.users(username) ON DELETE CASCADE,
 nombre VARCHAR(100) NOT NULL,
 url_insercion VARCHAR(1000) NOT NULL,
 creado TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CONSTRAINT dashboards_power_bi_url_chk CHECK (url_insercion LIKE 'https://app.powerbi.com/reportEmbed?%' OR url_insercion LIKE 'https://app.fabric.microsoft.com/reportEmbed?%')
);
CREATE INDEX dashboards_power_bi_propietario_idx ON sistema.dashboards_power_bi(propietario);
