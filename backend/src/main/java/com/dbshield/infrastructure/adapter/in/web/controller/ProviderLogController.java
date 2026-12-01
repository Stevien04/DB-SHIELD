package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.service.DatabaseAccessService;
import com.dbshield.infrastructure.service.IntegrationKeyService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * Detección por logs del proveedor (respaldo). El proveedor de la nube, o un reenviador
 * pequeño (Lambda, Azure Function, sink de Cloud Logging), envía lotes de logs de UNA base
 * con una clave de logs. El backend los pasa por la red interna al agente, que los revisa
 * con el núcleo y registra solo los hallazgos (regla, usuario, origen), nunca el SQL.
 * Nada del lote se guarda en el backend.
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/provider-logs")
public class ProviderLogController {
    static final int MAX_BATCH = 8 * 1024 * 1024;
    private static final Set<String> FORMATS = Set.of("postgres", "mysql-general", "mysql-audit");

    private final IntegrationKeyService keys;
    private final DatabaseAccessService access;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Semaphore capacity = new Semaphore(4);
    private final String agentUrl;
    private final String eventsDir;

    public ProviderLogController(IntegrationKeyService keys, DatabaseAccessService access, ObjectMapper json,
                                 @Value("${DBSHIELD_AGENT_LOGS_URL:http://sql-proxy:9103}") String agentUrl,
                                 @Value("${DBSHIELD_PROXY_EVENTS_DIR:}") String eventsDir) {
        this.keys = keys;
        this.access = access;
        this.json = json;
        this.agentUrl = agentUrl;
        this.eventsDir = eventsDir;
    }

    public record KeyRequest(@NotNull Long databaseId, @NotBlank @Size(max = 100) String name) {}

    @PostMapping("/keys")
    public Map<String, Object> createKey(Principal user, @Valid @RequestBody KeyRequest req) {
        return keys.createLogKey(user.getName(), req.databaseId(), req.name().trim());
    }

    @GetMapping("/keys")
    public List<Map<String, Object>> listKeys(Principal user, @RequestParam long databaseId) {
        return keys.listLogKeys(user.getName(), databaseId);
    }

    /**
     * Recibe un lote: texto plano (líneas del log) o el JSON del proveedor (CloudWatch
     * {@code logEvents}, Azure {@code records}, Cloud Logging {@code textPayload}).
     */
    @PostMapping(value = "/ingest/{databaseId}", consumes = "*/*")
    public Map<String, Object> ingest(@PathVariable long databaseId,
                                      @RequestHeader(value = "X-API-Key", required = false) String key,
                                      @RequestParam(defaultValue = "") String format,
                                      @RequestBody byte[] body) {
        String owner = keys.authenticateLogs(key, databaseId);
        var db = access.require(owner, databaseId, false);
        if (body.length > MAX_BATCH) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Lote demasiado grande (máximo 8 MiB).");
        boolean mysql = "MYSQL".equalsIgnoreCase(db.getType());
        String chosen = format.isBlank() ? (mysql ? "mysql-general" : "postgres") : format;
        if (!FORMATS.contains(chosen)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Formato desconocido: usa postgres, mysql-general o mysql-audit.");
        if (!capacity.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Hay muchos lotes en proceso. Reintenta en unos segundos.");
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(agentUrl + "/provider-logs?connection=" + databaseId
                            + "&engine=" + (mysql ? "mysql" : "postgresql") + "&format=" + chosen))
                    .timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Bearer " + agentToken())
                    .header("Content-Type", "text/plain; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                log.warn("El agente rechazó un lote de logs de la base {}: {}", databaseId, response.statusCode());
                throw new ResponseStatusException(response.statusCode() == 400 ? HttpStatus.BAD_REQUEST : HttpStatus.BAD_GATEWAY,
                        "El agente no pudo procesar el lote.");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> result = json.readValue(response.body(), Map.class);
            return result;
        } catch (IOException error) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "El agente DB-Shield no está disponible.");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Procesamiento interrumpido.");
        } finally {
            capacity.release();
        }
    }

    /** El agente crea el token en la carpeta de eventos compartida. */
    private String agentToken() throws IOException {
        if (eventsDir.isBlank()) throw new IOException("Sin carpeta de eventos");
        return Files.readString(Path.of(eventsDir, "provider-logs.token")).trim();
    }
}
