-- DB-Shield 2.0: auditoría y cuarentena dentro de la base (extensión dbshield).
--
-- AUDITORÍA: un trigger guarda quién cambió qué, con los valores de antes y después.
--   SELECT dbshield.audit_table('public.clientes', 'id');
-- CUARENTENA: un trigger revisa cada fila que se inserta o actualiza. Si un valor trae una
--   inyección SQL o un script (XSS), la fila NO se escribe: queda retenida en
--   dbshield.quarantine hasta que el DBA la restaure o la depure.
--   SELECT dbshield.protect_table('public.clientes', 'id');
--
-- Las tablas de DB-Shield pertenecen al superusuario que creó la extensión. Los triggers son
-- SECURITY DEFINER: el usuario de la aplicación no necesita (ni tiene) permisos sobre ellas.

-- ---------------------------------------------------------------- Auditoría
CREATE TABLE dbshield.audit_log (
    id           bigserial PRIMARY KEY,
    momento      timestamptz NOT NULL DEFAULT clock_timestamp(),
    tabla        text        NOT NULL,
    operacion    text        NOT NULL CHECK (operacion IN ('INSERT', 'UPDATE', 'DELETE')),
    clave        text,
    antes        jsonb,
    despues      jsonb,
    usuario_bd   text        NOT NULL DEFAULT session_user,
    usuario_app  text,
    ip_cliente   text,
    ip_conexion  inet        DEFAULT inet_client_addr(),
    transaccion  bigint      NOT NULL DEFAULT txid_current()
);
CREATE INDEX audit_log_tabla_momento ON dbshield.audit_log (tabla, momento DESC);
COMMENT ON TABLE dbshield.audit_log IS 'DB-Shield: cambios registrados por trigger (solo inserción).';

-- Contexto que declara la aplicación (SET dbshield.usuario_app / dbshield.ip_cliente).
CREATE FUNCTION dbshield._usuario_app() RETURNS text LANGUAGE sql STABLE
    AS $$ SELECT nullif(current_setting('dbshield.usuario_app', true), '') $$;
CREATE FUNCTION dbshield._ip_cliente() RETURNS text LANGUAGE sql STABLE
    AS $$ SELECT nullif(current_setting('dbshield.ip_cliente', true), '') $$;

CREATE FUNCTION dbshield.audit_trigger() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, dbshield AS $$
DECLARE
    v_antes   jsonb;
    v_despues jsonb;
    v_clave   text := TG_ARGV[0];
BEGIN
    IF TG_OP IN ('UPDATE', 'DELETE') THEN v_antes := to_jsonb(OLD); END IF;
    IF TG_OP IN ('INSERT', 'UPDATE') THEN v_despues := to_jsonb(NEW); END IF;
    IF TG_OP = 'UPDATE' AND v_antes = v_despues THEN RETURN NULL; END IF;
    INSERT INTO dbshield.audit_log (tabla, operacion, clave, antes, despues, usuario_app, ip_cliente)
    VALUES (format('%I.%I', TG_TABLE_SCHEMA, TG_TABLE_NAME), TG_OP,
            coalesce(v_despues ->> v_clave, v_antes ->> v_clave), v_antes, v_despues,
            dbshield._usuario_app(), dbshield._ip_cliente());
    RETURN NULL;
END $$;

-- La bitácora no se puede modificar ni borrar (ni siquiera por el dueño de la tabla auditada).
-- Un superusuario podría desactivar este trigger: por eso las aplicaciones usan roles sin superusuario.
CREATE FUNCTION dbshield._solo_insercion() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'DB-Shield: % es de solo inserción', TG_TABLE_NAME USING ERRCODE = '42501';
END $$;
CREATE TRIGGER audit_log_solo_insercion BEFORE UPDATE OR DELETE ON dbshield.audit_log
    FOR EACH ROW EXECUTE FUNCTION dbshield._solo_insercion();
CREATE TRIGGER audit_log_sin_truncate BEFORE TRUNCATE ON dbshield.audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION dbshield._solo_insercion();

CREATE FUNCTION dbshield.audit_table(p_tabla regclass, p_clave text DEFAULT 'id') RETURNS void
LANGUAGE plpgsql SET search_path = pg_catalog, dbshield SET client_min_messages = warning AS $$
BEGIN
    EXECUTE format('DROP TRIGGER IF EXISTS dbshield_auditoria ON %s', p_tabla);
    EXECUTE format('CREATE TRIGGER dbshield_auditoria AFTER INSERT OR UPDATE OR DELETE ON %s '
                   'FOR EACH ROW EXECUTE FUNCTION dbshield.audit_trigger(%L)', p_tabla, p_clave);
END $$;

-- ---------------------------------------------------------------- Cuarentena
CREATE TABLE dbshield.quarantine (
    id            bigserial PRIMARY KEY,
    detectado     timestamptz NOT NULL DEFAULT clock_timestamp(),
    tabla         text        NOT NULL,
    operacion     text        NOT NULL CHECK (operacion IN ('INSERT', 'UPDATE')),
    clave_columna text        NOT NULL,
    clave         text,
    columna       text        NOT NULL,
    motivo        text        NOT NULL,
    datos         jsonb,      -- la fila retenida; se borra al depurar
    estado        text        NOT NULL DEFAULT 'EN_CUARENTENA'
                              CHECK (estado IN ('EN_CUARENTENA', 'RESTAURADO', 'DEPURADO')),
    resuelto      timestamptz,
    resuelto_por  text,
    usuario_bd    text        NOT NULL DEFAULT session_user,
    usuario_app   text,
    ip_cliente    text,
    ip_conexion   inet        DEFAULT inet_client_addr()
);
CREATE INDEX quarantine_estado ON dbshield.quarantine (estado, detectado DESC);
COMMENT ON TABLE dbshield.quarantine IS 'DB-Shield: filas retenidas por contenido sospechoso.';

CREATE FUNCTION dbshield.quarantine_trigger() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, dbshield AS $$
DECLARE
    v_fila   jsonb := to_jsonb(NEW);
    v_campo  record;
    v_motivo text;
BEGIN
    -- Restaurar desde la cuarentena reescribe la fila sin volver a retenerla.
    IF current_setting('dbshield.restaurando', true) = 'on' THEN RETURN NEW; END IF;
    FOR v_campo IN SELECT key, value FROM jsonb_each_text(v_fila) WHERE value IS NOT NULL LOOP
        v_motivo := dbshield.suspicious_value(v_campo.value);
        IF v_motivo IS NOT NULL THEN
            INSERT INTO dbshield.quarantine (tabla, operacion, clave_columna, clave, columna, motivo, datos,
                                             usuario_app, ip_cliente)
            VALUES (format('%I.%I', TG_TABLE_SCHEMA, TG_TABLE_NAME), TG_OP, TG_ARGV[0], v_fila ->> TG_ARGV[0],
                    v_campo.key, v_motivo, v_fila, dbshield._usuario_app(), dbshield._ip_cliente());
            RAISE WARNING 'DB-Shield: fila enviada a cuarentena (columna %: %)', v_campo.key, v_motivo
                USING HINT = 'La fila no se escribió. El DBA puede restaurarla o depurarla desde DB-Shield.';
            RETURN NULL; -- la fila no llega a la tabla
        END IF;
    END LOOP;
    RETURN NEW;
END $$;

CREATE FUNCTION dbshield.protect_table(p_tabla regclass, p_clave text DEFAULT 'id') RETURNS void
LANGUAGE plpgsql SET search_path = pg_catalog, dbshield SET client_min_messages = warning AS $$
BEGIN
    EXECUTE format('DROP TRIGGER IF EXISTS dbshield_cuarentena ON %s', p_tabla);
    EXECUTE format('CREATE TRIGGER dbshield_cuarentena BEFORE INSERT OR UPDATE ON %s '
                   'FOR EACH ROW EXECUTE FUNCTION dbshield.quarantine_trigger(%L)', p_tabla, p_clave);
END $$;

-- Restaura la fila retenida: la inserta (o aplica la actualización) tal como llegó.
CREATE FUNCTION dbshield.quarantine_restore(p_id bigint) RETURNS text
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, dbshield AS $$
DECLARE
    q        dbshield.quarantine;
    v_tabla  regclass;
    v_cols   text;
    v_vals   text;
BEGIN
    SELECT * INTO q FROM dbshield.quarantine WHERE id = p_id AND estado = 'EN_CUARENTENA' FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'DB-Shield: el registro % no está en cuarentena', p_id USING ERRCODE = 'P0002';
    END IF;
    v_tabla := q.tabla::regclass;
    PERFORM set_config('dbshield.restaurando', 'on', true);
    IF q.operacion = 'INSERT' THEN
        EXECUTE format('INSERT INTO %s SELECT * FROM jsonb_populate_record(NULL::%s, $1)', v_tabla, v_tabla)
            USING q.datos;
    ELSE
        SELECT string_agg(quote_ident(k), ', '), string_agg('r.' || quote_ident(k), ', ')
          INTO v_cols, v_vals FROM jsonb_object_keys(q.datos) AS k;
        EXECUTE format('UPDATE %s AS t SET (%s) = (SELECT %s FROM jsonb_populate_record(NULL::%s, $1) AS r) '
                       'WHERE t.%I::text = $2', v_tabla, v_cols, v_vals, v_tabla, q.clave_columna)
            USING q.datos, q.clave;
    END IF;
    PERFORM set_config('dbshield.restaurando', 'off', true);
    UPDATE dbshield.quarantine SET estado = 'RESTAURADO', resuelto = clock_timestamp(), resuelto_por = session_user
     WHERE id = p_id;
    RETURN q.clave;
END $$;

-- Depura: la fila nunca se escribe y se borra el contenido malicioso retenido.
CREATE FUNCTION dbshield.quarantine_purge(p_id bigint) RETURNS text
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, dbshield AS $$
DECLARE v_clave text;
BEGIN
    UPDATE dbshield.quarantine SET estado = 'DEPURADO', datos = NULL, resuelto = clock_timestamp(),
           resuelto_por = session_user
     WHERE id = p_id AND estado = 'EN_CUARENTENA' RETURNING clave INTO v_clave;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'DB-Shield: el registro % no está en cuarentena', p_id USING ERRCODE = 'P0002';
    END IF;
    RETURN v_clave;
END $$;

-- ---------------------------------------------------------------- Permisos
-- Nadie más que el superusuario gestiona DB-Shield, salvo los roles que él autorice.
REVOKE ALL ON dbshield.audit_log, dbshield.quarantine FROM PUBLIC;
REVOKE ALL ON FUNCTION dbshield.audit_table(regclass, text), dbshield.protect_table(regclass, text),
                       dbshield.quarantine_restore(bigint), dbshield.quarantine_purge(bigint) FROM PUBLIC;

-- Autoriza a un rol (por ejemplo, el usuario con el que se conecta el backend de DB-Shield)
-- a leer la auditoría y la cuarentena, y a restaurar o depurar registros.
CREATE FUNCTION dbshield.grant_access(p_rol regrole) RETURNS void
LANGUAGE plpgsql SET search_path = pg_catalog, dbshield AS $$
BEGIN
    EXECUTE format('GRANT USAGE ON SCHEMA dbshield TO %s', p_rol);
    EXECUTE format('GRANT SELECT ON dbshield.audit_log, dbshield.quarantine TO %s', p_rol);
    EXECUTE format('GRANT EXECUTE ON FUNCTION dbshield.quarantine_restore(bigint), '
                   'dbshield.quarantine_purge(bigint) TO %s', p_rol);
END $$;
REVOKE ALL ON FUNCTION dbshield.grant_access(regrole) FROM PUBLIC;
