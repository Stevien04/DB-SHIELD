package com.dbshield.infrastructure.adapter.out.jira;

import com.dbshield.application.port.out.IssueTrackerPort;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** Cliente de la API REST v3 de Jira Cloud (correo + token de API, sin seguir redirecciones). */
@Component
public class JiraRestAdapter implements IssueTrackerPort {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json = new ObjectMapper();

    static class JiraException extends IllegalStateException {
        final int status;
        JiraException(int status, String message) { super(message); this.status = status; }
    }

    private JsonNode call(String site, String email, String token, String method, String path, Object body) {
        try {
            String auth = "Basic " + Base64.getEncoder().encodeToString((email + ":" + token).getBytes(StandardCharsets.UTF_8));
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(site + path)).timeout(Duration.ofSeconds(15))
                .header("Authorization", auth).header("Accept", "application/json");
            if (body != null) request.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            else request.method(method, HttpRequest.BodyPublishers.noBody());
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status == 401 || status == 403) throw new JiraException(status, "Jira rechazó las credenciales o el permiso (HTTP " + status + "). Revisa el correo, el token y el acceso al proyecto.");
            if (status >= 300) throw new JiraException(status, "Jira respondió HTTP " + status + ": " + summarize(response.body()));
            String text = response.body();
            return text == null || text.isBlank() ? json.nullNode() : json.readTree(text);
        } catch (JiraException error) { throw error; }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException("Conexión con Jira interrumpida."); }
        catch (Exception error) { throw new IllegalStateException("No se pudo conectar con Jira: " + error.getClass().getSimpleName()); }
    }

    private String summarize(String body) {
        try {
            JsonNode node = json.readTree(body);
            List<String> parts = new ArrayList<>();
            node.path("errorMessages").forEach(m -> parts.add(m.asText()));
            node.path("errors").fields().forEachRemaining(e -> parts.add(e.getKey() + ": " + e.getValue().asText()));
            String text = String.join("; ", parts);
            return text.isBlank() ? "sin detalle" : text.substring(0, Math.min(text.length(), 300));
        } catch (Exception ignored) { return "sin detalle"; }
    }

    private static String enc(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    static Map<String, Object> adf(List<String> lines) {
        List<Map<String, Object>> content = new ArrayList<>();
        for (String line : lines) {
            if (line == null || line.isBlank()) continue;
            content.add(Map.of("type", "paragraph", "content", List.of(Map.of("type", "text", "text", line))));
        }
        if (content.isEmpty()) content.add(Map.of("type", "paragraph", "content", List.of(Map.of("type", "text", "text", "-"))));
        return Map.of("type", "doc", "version", 1, "content", content);
    }

    @Override
    public Map<String, String> verify(String site, String email, String token, String projectKey) {
        JsonNode me = call(site, email, token, "GET", "/rest/api/3/myself", null);
        JsonNode project = call(site, email, token, "GET", "/rest/api/3/project/" + enc(projectKey), null);
        JsonNode chosen = null;
        List<String> preferred = List.of("task", "tarea", "incident", "incidente", "bug", "error");
        for (String name : preferred) for (JsonNode type : project.path("issueTypes"))
            if (chosen == null && !type.path("subtask").asBoolean(false) && type.path("name").asText().equalsIgnoreCase(name)) chosen = type;
        for (JsonNode type : project.path("issueTypes")) if (chosen == null && !type.path("subtask").asBoolean(false)) chosen = type;
        if (chosen == null) throw new IllegalStateException("El proyecto " + projectKey + " no tiene tipos de incidencia disponibles.");
        Map<String, String> out = new LinkedHashMap<>();
        out.put("usuario", me.path("displayName").asText(email));
        out.put("proyecto", project.path("name").asText(projectKey));
        out.put("issueTypeId", chosen.path("id").asText());
        out.put("issueTypeName", chosen.path("name").asText());
        return out;
    }

    @Override
    public String createIssue(Target t, String summary, List<String> description, String priorityId, List<String> labels) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("project", Map.of("key", t.projectKey()));
        fields.put("summary", summary.length() > 250 ? summary.substring(0, 250) : summary);
        fields.put("issuetype", Map.of("id", t.issueTypeId()));
        fields.put("labels", labels);
        fields.put("description", adf(description));
        if (priorityId != null) fields.put("priority", Map.of("id", priorityId));
        if (t.assigneeId() != null && !t.assigneeId().isBlank()) fields.put("assignee", Map.of("accountId", t.assigneeId()));
        JsonNode created = null;
        // Algunos proyectos (team-managed / plan Free) no tienen prioridad o asignado en la pantalla de creación:
        // se reintenta quitando primero la prioridad y luego el asignado.
        for (int attempt = 0; created == null; attempt++) {
            try { created = call(t.site(), t.email(), t.token(), "POST", "/rest/api/3/issue", Map.of("fields", fields)); }
            catch (JiraException error) {
                if (error.status != 400) throw error;
                if (fields.remove("priority") == null && fields.remove("assignee") == null) throw error;
                if (attempt > 2) throw error;
            }
        }
        String key = created.path("key").asText();
        if (key.isBlank()) throw new IllegalStateException("Jira no devolvió la clave de la incidencia.");
        return key;
    }

    @Override
    public Optional<Map<String, String>> findAssignee(Target t, String email) {
        JsonNode users = call(t.site(), t.email(), t.token(), "GET", "/rest/api/3/user/assignable/search?project=" + enc(t.projectKey()) + "&query=" + enc(email) + "&maxResults=10", null);
        JsonNode chosen = null;
        for (JsonNode u : users) if (email.equalsIgnoreCase(u.path("emailAddress").asText())) chosen = u;   // correo visible
        if (chosen == null && users.size() == 1) chosen = users.get(0);                                    // correo oculto por privacidad
        if (chosen == null || chosen.path("accountId").asText().isBlank()) return Optional.empty();
        return Optional.of(Map.of("accountId", chosen.path("accountId").asText(), "nombre", chosen.path("displayName").asText(email)));
    }

    @Override
    public void comment(Target t, String issueKey, String text) {
        call(t.site(), t.email(), t.token(), "POST", "/rest/api/3/issue/" + enc(issueKey) + "/comment", Map.of("body", adf(List.of(text))));
    }

    @Override
    public boolean isDone(Target t, String issueKey) {
        try {
            JsonNode issue = call(t.site(), t.email(), t.token(), "GET", "/rest/api/3/issue/" + enc(issueKey) + "?fields=status", null);
            return "done".equals(issue.path("fields").path("status").path("statusCategory").path("key").asText());
        } catch (JiraException error) {
            if (error.status == 404) return true;   // borrada en Jira: abrir otra
            throw error;
        }
    }

    @Override
    public boolean close(Target t, String issueKey) {
        JsonNode transitions = call(t.site(), t.email(), t.token(), "GET", "/rest/api/3/issue/" + enc(issueKey) + "/transitions", null);
        for (JsonNode tr : transitions.path("transitions"))
            if ("done".equals(tr.path("to").path("statusCategory").path("key").asText())) {
                call(t.site(), t.email(), t.token(), "POST", "/rest/api/3/issue/" + enc(issueKey) + "/transitions", Map.of("transition", Map.of("id", tr.path("id").asText())));
                return true;
            }
        return false;
    }
}
