package com.dbshield.infrastructure.service;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.security.*;
import java.nio.charset.StandardCharsets;
@Service @RequiredArgsConstructor
public class IntegrationKeyService {
    private final JdbcTemplate jdbc;
    private final DatabaseAccessService access;
    public record Grant(long id, String owner, long databaseId, boolean writes) {}
    public static String fingerprint(String key) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception error) { throw new IllegalStateException(error); }
    }
    public Map<String,Object> create(String owner, long databaseId, String name, boolean writes) {
        access.require(owner, databaseId, true);
        byte[] random = new byte[32]; new SecureRandom().nextBytes(random);
        String key = "dbs_" + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        Long id = jdbc.queryForObject("INSERT INTO sistema.claves_api(propietario,conexion_id,nombre,huella,prefijo,permite_escritura) VALUES (?,?,?,?,?,?) RETURNING id", Long.class, owner,databaseId,name,fingerprint(key),key.substring(0,12),writes);
        return Map.of("id",id,"key",key,"message","Guarda esta clave. Solo se muestra una vez; vence en 30 días.");
    }
    public List<Map<String,Object>> list(String owner, long databaseId) {
        access.require(owner,databaseId,false);
        return jdbc.queryForList("SELECT id,nombre,prefijo,permite_escritura,activa,creada,vence FROM sistema.claves_api WHERE propietario=? AND conexion_id=? ORDER BY id DESC",owner,databaseId);
    }
    public void revoke(String owner, long id) {
        if (jdbc.update("UPDATE sistema.claves_api SET activa=false WHERE id=? AND propietario=?",id,owner)!=1) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Clave no encontrada.");
    }
    public Grant authenticate(String key, long databaseId) {
        if (key==null || !key.matches("dbs_[A-Za-z0-9_-]{43}")) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Clave de API inválida.");
        var grants=jdbc.query("SELECT k.id,k.propietario,k.conexion_id,k.permite_escritura FROM sistema.claves_api k JOIN public.users u ON u.username=k.propietario WHERE k.huella=? AND k.alcance='CONSULTAS' AND k.activa=true AND k.vence>CURRENT_TIMESTAMP AND u.is_active=true",
            (rs,row)->new Grant(rs.getLong(1),rs.getString(2),rs.getLong(3),rs.getBoolean(4)),fingerprint(key));
        if (grants.size()!=1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Clave de API inválida o vencida.");
        Grant grant=grants.getFirst();
        if (grant.databaseId()!=databaseId) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Esta clave no tiene acceso a esa base.");
        access.require(grant.owner(),databaseId,true);
        return grant;
    }
    // --- Claves de logs: el proveedor (o su reenviador) envía logs de UNA base; nunca ejecutan SQL ---
    public static final int LOG_KEY_DAYS = 365;
    public Map<String,Object> createLogKey(String owner, long databaseId, String name) {
        access.require(owner, databaseId, true);
        byte[] random = new byte[32]; new SecureRandom().nextBytes(random);
        String key = "dbl_" + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        var expires = java.sql.Timestamp.from(java.time.Instant.now().plus(java.time.Duration.ofDays(LOG_KEY_DAYS)));
        var keyHolder = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(connection -> {
            var ps = connection.prepareStatement("INSERT INTO sistema.claves_api(propietario,conexion_id,nombre,huella,prefijo,permite_escritura,alcance,vence) VALUES (?,?,?,?,?,false,'LOGS',?)", new String[] {"id"});
            ps.setString(1, owner); ps.setLong(2, databaseId); ps.setString(3, name); ps.setString(4, fingerprint(key));
            ps.setString(5, key.substring(0,12)); ps.setTimestamp(6, expires);
            return ps;
        }, keyHolder);
        Number id = keyHolder.getKey();
        return Map.of("id",id,"key",key,"message","Guarda esta clave en el reenviador de logs. Solo se muestra una vez; vence en "+LOG_KEY_DAYS+" días.");
    }
    public List<Map<String,Object>> listLogKeys(String owner, long databaseId) {
        access.require(owner,databaseId,false);
        return jdbc.queryForList("SELECT id,nombre,prefijo,activa,creada,vence FROM sistema.claves_api WHERE propietario=? AND conexion_id=? AND alcance='LOGS' ORDER BY id DESC",owner,databaseId);
    }
    /** Dueño de una clave de logs válida para esa base. */
    public String authenticateLogs(String key, long databaseId) {
        if (key==null || !key.matches("dbl_[A-Za-z0-9_-]{43}")) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Clave de logs inválida.");
        var rows=jdbc.query("SELECT k.propietario,k.conexion_id FROM sistema.claves_api k JOIN public.users u ON u.username=k.propietario WHERE k.huella=? AND k.alcance='LOGS' AND k.activa=true AND k.vence>CURRENT_TIMESTAMP AND u.is_active=true",
            (rs,row)->Map.entry(rs.getString(1),rs.getLong(2)),fingerprint(key));
        if (rows.size()!=1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Clave de logs inválida o vencida.");
        if (rows.getFirst().getValue()!=databaseId) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Esta clave no tiene acceso a esa base.");
        access.require(rows.getFirst().getKey(),databaseId,false);
        return rows.getFirst().getKey();
    }

    // --- Claves de reportes (Power BI): solo lectura de métricas propias, nunca ejecutan SQL ---
    public static final int REPORT_KEY_DAYS = 90;
    public Map<String,Object> createReportKey(String owner, String name) {
        byte[] random = new byte[32]; new SecureRandom().nextBytes(random);
        String key = "dbr_" + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        var expires = java.sql.Timestamp.from(java.time.Instant.now().plus(java.time.Duration.ofDays(REPORT_KEY_DAYS)));
        Long id = jdbc.queryForObject("INSERT INTO sistema.claves_api(propietario,conexion_id,nombre,huella,prefijo,permite_escritura,alcance,vence) VALUES (?,NULL,?,?,?,false,'REPORTES',?) RETURNING id", Long.class, owner,name,fingerprint(key),key.substring(0,12),expires);
        return Map.of("id",id,"key",key,"message","Guarda esta clave. Solo se muestra una vez; vence en "+REPORT_KEY_DAYS+" días.");
    }
    public List<Map<String,Object>> listReportKeys(String owner) {
        return jdbc.queryForList("SELECT id,nombre,prefijo,activa,creada,vence FROM sistema.claves_api WHERE propietario=? AND alcance='REPORTES' ORDER BY id DESC",owner);
    }
    /** Devuelve el usuario dueño de una clave de reportes válida. */
    public String authenticateReports(String key) {
        if (key==null || !key.matches("dbr_[A-Za-z0-9_-]{43}")) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Clave de reportes inválida.");
        var owners=jdbc.queryForList("SELECT k.propietario FROM sistema.claves_api k JOIN public.users u ON u.username=k.propietario WHERE k.huella=? AND k.alcance='REPORTES' AND k.activa=true AND k.vence>CURRENT_TIMESTAMP AND u.is_active=true",String.class,fingerprint(key));
        if (owners.size()!=1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Clave de reportes inválida o vencida.");
        return owners.getFirst();
    }
}
