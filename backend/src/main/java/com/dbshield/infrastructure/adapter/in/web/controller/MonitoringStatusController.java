package com.dbshield.infrastructure.adapter.in.web.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Estado real de Grafana y Prometheus para el panel de Observabilidad (solo ADMIN_DBA).
 * Las URLs son internas (red de Docker) y fijas por configuración: el usuario no puede cambiarlas.
 * Solo se consultan endpoints públicos de salud; no se envían credenciales.
 */
@RestController
@RequestMapping("/api/v1/admin/observability")
@PreAuthorize("hasRole('ADMIN_DBA')")
public class MonitoringStatusController {
    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json = new ObjectMapper();
    private final String grafanaUrl;
    private final String prometheusUrl;

    public MonitoringStatusController(@Value("${GRAFANA_INTERNAL_URL:}") String grafanaUrl,
                                      @Value("${PROMETHEUS_INTERNAL_URL:}") String prometheusUrl) {
        this.grafanaUrl = trim(grafanaUrl);
        this.prometheusUrl = trim(prometheusUrl);
    }

    @GetMapping("/monitoring")
    public Map<String, Object> monitoring() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("grafana", grafana());
        result.put("prometheus", prometheus());
        return result;
    }

    private Map<String, Object> grafana() {
        if (grafanaUrl.isEmpty()) return status(null, "GRAFANA_INTERNAL_URL no está configurada en el backend.");
        try {
            HttpResponse<String> r = get(grafanaUrl + "/api/health");
            if (r.statusCode() != 200) return status(false, "Grafana respondió HTTP " + r.statusCode() + ".");
            JsonNode body = json.readTree(r.body());
            boolean ok = "ok".equals(body.path("database").asText());
            Map<String, Object> s = status(ok, ok ? "Grafana responde y su base interna está operativa."
                    : "Grafana responde, pero su base interna no está lista.");
            if (body.hasNonNull("version")) s.put("version", body.get("version").asText());
            return s;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return status(false, "No se pudo contactar a Grafana.");
        }
    }

    private Map<String, Object> prometheus() {
        if (prometheusUrl.isEmpty()) return status(null, "PROMETHEUS_INTERNAL_URL no está configurada en el backend.");
        try {
            HttpResponse<String> r = get(prometheusUrl + "/api/v1/query?query=up");
            if (r.statusCode() != 200) return status(false, "Prometheus respondió HTTP " + r.statusCode() + ".");
            JsonNode results = json.readTree(r.body()).path("data").path("result");
            int total = 0, up = 0;
            for (JsonNode t : results) {
                total++;
                if ("1".equals(t.path("value").path(1).asText())) up++;
            }
            Map<String, Object> s = status(true, up + " de " + total + " objetivos de métricas activos.");
            s.put("targetsUp", up);
            s.put("targetsTotal", total);
            return s;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return status(false, "No se pudo contactar a Prometheus.");
        }
    }

    private HttpResponse<String> get(String url) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT).GET().build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static Map<String, Object> status(Boolean available, String detail) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("available", available);
        s.put("detail", detail);
        return s;
    }

    private static String trim(String url) {
        String u = url == null ? "" : url.trim();
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }
}
