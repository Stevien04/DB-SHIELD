package com.dbshield.infrastructure.adapter.out.jdbc;

import com.dbshield.application.port.out.ClientDatabasePort;
import com.dbshield.domain.model.ClientDatabase;
import com.dbshield.domain.model.DbType;
import com.dbshield.domain.model.Threat;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
@lombok.RequiredArgsConstructor
public class DynamicJdbcAdapter implements ClientDatabasePort {

    private final SelectedDatabaseConnection connector;
    private String identifier(String value) {
        if (value == null || !value.matches("[A-Za-z_][A-Za-z0-9_]*"))
            throw new IllegalArgumentException("Configura un identificador de cuarentena válido");
        return value;
    }

    @Override
    public List<String> extractTables(ClientDatabase db) {
        List<String> tables = new ArrayList<>();
        try (Connection conn = connector.open(db)) {
            DatabaseMetaData metaData = conn.getMetaData();
            String schema = db.getDbType() == DbType.POSTGRES ? "public" : null;
            try (ResultSet rs = metaData.getTables(null, schema, "%", new String[]{"TABLE"})) {
                while (rs.next()) {
                    tables.add(rs.getString("TABLE_NAME"));
                }
            }
        } catch (Exception e) {
            log.error("Error extrayendo tablas", e);
        }
        return tables;
    }

    @Override
    public Map<String, String> extractColumnsWithTypes(ClientDatabase db, String tableName) {
        Map<String, String> columns = new HashMap<>();
        try (Connection conn = connector.open(db)) {
            DatabaseMetaData metaData = conn.getMetaData();
            String schema = db.getDbType() == DbType.POSTGRES ? "public" : null;
            try (ResultSet rs = metaData.getColumns(null, schema, tableName, "%")) {
                while (rs.next()) {
                    columns.put(rs.getString("COLUMN_NAME"), rs.getString("TYPE_NAME"));
                }
            }
        } catch (Exception e) {
            log.error("Error extrayendo columnas", e);
        }
        return columns;
    }

    @Override
    public void quarantineRecord(ClientDatabase db, String tableName, String pkColumn, String flagColumn, String pkValue) {
        String query = String.format("UPDATE %s SET %s = TRUE WHERE %s = ?", identifier(tableName), identifier(flagColumn), identifier(pkColumn));
        executeUpdate(db, query, pkValue);
    }

    @Override
    public void restoreRecord(ClientDatabase db, String tableName, String pkColumn, String flagColumn, String pkValue) {
        String query = String.format("UPDATE %s SET %s = FALSE WHERE %s = ?", identifier(tableName), identifier(flagColumn), identifier(pkColumn));
        executeUpdate(db, query, pkValue);
    }

    @Override
    public void deleteRecord(ClientDatabase db, String tableName, String pkColumn, String pkValue) {
        String query = String.format("DELETE FROM %s WHERE %s = ?", identifier(tableName), identifier(pkColumn));
        executeUpdate(db, query, pkValue);
    }

    private void executeUpdate(ClientDatabase db, String sql, String pkValue) {
        try (Connection conn = connector.open(db);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            conn.setAutoCommit(false);
            ps.setObject(1, pkValue);
            ps.setQueryTimeout(5);
            if (ps.executeUpdate() != 1) {
                conn.rollback();
                throw new IllegalStateException("Se esperaba modificar exactamente un registro");
            }
            conn.commit();
        } catch (Exception e) {
            log.error("Error ejecutando update JDBC", e);
            throw new RuntimeException(e);
        }
    }

    @Override
    public List<Threat> findQuarantinedRecords(ClientDatabase db) {
        List<Threat> threats = new ArrayList<>();
        if (db.getQuarantineTable() != null && db.getQuarantineFlagColumn() != null) threats.addAll(findFlaggedRecords(db));
        if (db.getDbType() == DbType.POSTGRES) threats.addAll(findRetainedRecords(db));
        return threats;
    }

    /** Cuarentena por columna-bandera configurada en la conexión (modo original). */
    private List<Threat> findFlaggedRecords(ClientDatabase db) {
        List<Threat> threats = new ArrayList<>();
        String sql = String.format("SELECT %s FROM %s WHERE %s = TRUE",
            identifier(db.getQuarantinePkColumn()), identifier(db.getQuarantineTable()), identifier(db.getQuarantineFlagColumn()));
        try (Connection conn = connector.open(db);
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                threats.add(Threat.builder()
                    .clientDatabaseId(db.getId())
                    .tableName(db.getQuarantineTable())
                    .recordPk(rs.getString(1))
                    .isQuarantined(true)
                    .threatType("Marcado en la base de origen")
                    .source("FLAG")
                    .build());
            }
        } catch (Exception e) {
            log.error("Error consultando cuarentena en vivo", e);
            throw new IllegalStateException("No se pudo consultar la cuarentena", e);
        }
        return threats;
    }

    /**
     * Filas retenidas por la extensión dbshield (dbshield.quarantine). Si la base no tiene la
     * extensión, o el usuario de la conexión no tiene permiso (dbshield.grant_access), no hay nada.
     */
    private List<Threat> findRetainedRecords(ClientDatabase db) {
        List<Threat> threats = new ArrayList<>();
        String sql = "SELECT id, tabla, columna, clave, motivo, detectado, usuario_app, usuario_bd "
            + "FROM dbshield.quarantine WHERE estado = 'EN_CUARENTENA' ORDER BY detectado DESC LIMIT 500";
        try (Connection conn = connector.open(db)) {
            if (!readable(conn, "dbshield.quarantine")) return threats;
            try (PreparedStatement ps = conn.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    threats.add(Threat.builder()
                        .id(rs.getLong("id"))
                        .clientDatabaseId(db.getId())
                        .tableName(rs.getString("tabla"))
                        .columnName(rs.getString("columna"))
                        .recordPk("q:" + rs.getLong("id"))
                        .originalPk(rs.getString("clave"))
                        .threatType(rs.getString("motivo"))
                        .detectedAt(rs.getTimestamp("detectado").toLocalDateTime())
                        .appUser(rs.getString("usuario_app"))
                        .databaseUser(rs.getString("usuario_bd"))
                        .isQuarantined(true)
                        .source("EXTENSION")
                        .build());
                }
            }
        } catch (Exception e) {
            log.warn("No se pudo leer dbshield.quarantine en {}: {}", db.getName(), e.getMessage());
        }
        return threats;
    }

    @Override
    public void restoreExtensionQuarantine(ClientDatabase db, long quarantineId) {
        callQuarantineFunction(db, "SELECT dbshield.quarantine_restore(?)", quarantineId);
    }

    @Override
    public void purgeExtensionQuarantine(ClientDatabase db, long quarantineId) {
        callQuarantineFunction(db, "SELECT dbshield.quarantine_purge(?)", quarantineId);
    }

    private void callQuarantineFunction(ClientDatabase db, String sql, long id) {
        try (Connection conn = connector.open(db); PreparedStatement ps = conn.prepareStatement(sql)) {
            conn.setAutoCommit(false);
            ps.setLong(1, id);
            ps.setQueryTimeout(10);
            ps.execute();
            conn.commit();
        } catch (Exception e) {
            log.error("Error gestionando la cuarentena de la extensión", e);
            throw new IllegalStateException("No se pudo gestionar el registro en cuarentena: " + e.getMessage(), e);
        }
    }

    @Override
    public List<Map<String, Object>> findAuditTrail(ClientDatabase db, int limit) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (db.getDbType() != DbType.POSTGRES) return rows;
        String sql = "SELECT id, momento, tabla, operacion, clave, antes::text AS antes, despues::text AS despues, "
            + "usuario_bd, usuario_app, ip_cliente, host(ip_conexion) AS ip_conexion "
            + "FROM dbshield.audit_log ORDER BY id DESC LIMIT ?";
        try (Connection conn = connector.open(db)) {
            if (!readable(conn, "dbshield.audit_log")) return rows;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, Math.max(1, Math.min(limit, 500)));
                ps.setQueryTimeout(10);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> row = new java.util.LinkedHashMap<>();
                        row.put("id", rs.getLong("id"));
                        row.put("momento", rs.getTimestamp("momento").toInstant().toString());
                        for (String column : List.of("tabla", "operacion", "clave", "antes", "despues",
                                "usuario_bd", "usuario_app", "ip_cliente", "ip_conexion")) row.put(column, rs.getString(column));
                        rows.add(row);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("No se pudo leer dbshield.audit_log en {}: {}", db.getName(), e.getMessage());
            throw new IllegalStateException("No se pudo leer la auditoría de la base", e);
        }
        return rows;
    }

    /** La tabla existe (extensión instalada) y el usuario de la conexión puede leerla. */
    private static boolean readable(Connection conn, String table) throws java.sql.SQLException {
        // CASE evalúa en orden: sin el esquema o sin USAGE, to_regclass fallaría con "permission denied".
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT CASE WHEN NOT EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'dbshield') THEN false "
                + "WHEN NOT has_schema_privilege('dbshield', 'USAGE') THEN false "
                + "ELSE has_table_privilege(to_regclass(?), 'SELECT') IS TRUE END")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() && rs.getBoolean(1); }
        }
    }
}
