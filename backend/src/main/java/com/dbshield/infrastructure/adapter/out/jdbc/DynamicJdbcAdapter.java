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
        if (db.getQuarantineTable() == null || db.getQuarantineFlagColumn() == null) return threats;
        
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
                    .build());
            }
        } catch (Exception e) {
            log.error("Error consultando cuarentena en vivo", e);
            throw new IllegalStateException("No se pudo consultar la cuarentena", e);
        }
        return threats;
    }
}
