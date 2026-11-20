package com.dbshield.infrastructure.service;

import com.dbshield.application.port.out.AuditPort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Informes de Power BI que cada usuario publica en SU cuenta de Power BI y visualiza embebidos en DB-Shield
 * ("embed for your organization" / inserción segura). DB-Shield solo guarda el enlace; Microsoft exige que el
 * visitante inicie sesión y tenga permiso sobre el informe, así que el enlace no expone datos por sí solo.
 */
@Service @RequiredArgsConstructor
public class PowerBiDashboardService {
    public static final int MAX_POR_USUARIO = 20;
    private static final Set<String> HOSTS = Set.of("app.powerbi.com", "app.fabric.microsoft.com");
    private static final Pattern GUID = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern PAGE = Pattern.compile("[A-Za-z0-9_-]{1,100}");

    private final JdbcTemplate jdbc;
    private final AuditPort audit;

    /**
     * Acepta solo enlaces de inserción segura de Power BI (…/reportEmbed?reportId=GUID…) y los reconstruye
     * con parámetros conocidos. Rechaza "Publicar en la web" (/view?r=), que deja el informe público.
     */
    public static String normalizeEmbedUrl(String raw) {
        if (raw == null || raw.isBlank()) throw bad("Pega el enlace de inserción de tu informe.");
        String text = raw.trim();
        var iframe = Pattern.compile("src\\s*=\\s*\"([^\"]+)\"").matcher(text);   // también acepta el código <iframe …>
        if (iframe.find()) text = iframe.group(1).replace("&amp;", "&");
        if (text.length() > 2000) throw bad("El enlace es demasiado largo.");
        URI uri;
        try { uri = URI.create(text); } catch (IllegalArgumentException error) { throw bad("El enlace no es una URL válida."); }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || !HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT)) || uri.getPort() != -1 || uri.getUserInfo() != null)
            throw bad("Solo se aceptan enlaces de https://app.powerbi.com.");
        String path = uri.getPath() == null ? "" : uri.getPath();
        if (path.equals("/view")) throw bad("Ese es un enlace de \"Publicar en la web\" (público para cualquiera). Usa Archivo → Insertar informe → Sitio web o portal.");
        if (!path.equals("/reportEmbed")) throw bad("Usa el enlace de Archivo → Insertar informe → Sitio web o portal (contiene /reportEmbed).");

        Map<String, String> query = new LinkedHashMap<>();
        if (uri.getRawQuery() != null) for (String part : uri.getRawQuery().split("&")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            query.putIfAbsent(URLDecoder.decode(part.substring(0, eq), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT),
                    URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8));
        }
        String reportId = query.get("reportid");
        if (reportId == null || !GUID.matcher(reportId).matches()) throw bad("El enlace no contiene un reportId válido.");
        StringBuilder out = new StringBuilder("https://").append(uri.getHost().toLowerCase(Locale.ROOT)).append("/reportEmbed?reportId=").append(reportId.toLowerCase(Locale.ROOT));
        for (String name : List.of("groupId", "ctid")) {
            String value = query.get(name.toLowerCase(Locale.ROOT));
            if (value != null) {
                if (!GUID.matcher(value).matches()) throw bad("El parámetro " + name + " no es válido.");
                out.append('&').append(name).append('=').append(value.toLowerCase(Locale.ROOT));
            }
        }
        String page = query.get("pagename");
        if (page != null) {
            if (!PAGE.matcher(page).matches()) throw bad("El parámetro pageName no es válido.");
            out.append("&pageName=").append(page);
        }
        return out.append("&autoAuth=true").toString();
    }

    public List<Map<String, Object>> list(String owner) {
        return jdbc.queryForList("SELECT id,nombre,url_insercion,creado FROM sistema.dashboards_power_bi WHERE propietario=? ORDER BY id", owner);
    }

    public Map<String, Object> create(String owner, String name, String rawUrl) {
        String cleanName = name == null ? "" : name.trim();
        if (cleanName.isEmpty() || cleanName.length() > 100) throw bad("El nombre debe tener entre 1 y 100 caracteres.");
        String url = normalizeEmbedUrl(rawUrl);
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM sistema.dashboards_power_bi WHERE propietario=?", Integer.class, owner);
        if (count != null && count >= MAX_POR_USUARIO) throw bad("Puedes guardar hasta " + MAX_POR_USUARIO + " informes.");
        Long id = jdbc.queryForObject("INSERT INTO sistema.dashboards_power_bi(propietario,nombre,url_insercion) VALUES (?,?,?) RETURNING id", Long.class, owner, cleanName, url);
        audit.logAdminAction(owner, "POWERBI_DASHBOARD_ADDED", "Informe Power BI agregado: " + cleanName);
        return Map.of("id", id, "nombre", cleanName, "url_insercion", url);
    }

    public void delete(String owner, long id) {
        if (jdbc.update("DELETE FROM sistema.dashboards_power_bi WHERE id=? AND propietario=?", id, owner) != 1)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Informe no encontrado.");
        audit.logAdminAction(owner, "POWERBI_DASHBOARD_REMOVED", "Informe Power BI eliminado: id " + id);
    }

    private static ResponseStatusException bad(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }
}
