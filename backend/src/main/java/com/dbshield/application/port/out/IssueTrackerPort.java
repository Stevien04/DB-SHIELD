package com.dbshield.application.port.out;

import java.util.List;
import java.util.Map;

/** Gestor de incidencias externo (Jira Cloud). */
public interface IssueTrackerPort {
    record Target(String site, String email, String token, String projectKey, String issueTypeId, String assigneeId) {}

    /** Comprueba credenciales y proyecto. Devuelve usuario, proyecto, issueTypeId e issueTypeName. */
    Map<String, String> verify(String site, String email, String token, String projectKey);

    /** Crea una incidencia y devuelve su clave (p. ej. SEC-12). */
    /** Busca un usuario asignable en el proyecto por correo. Devuelve accountId y nombre, o vacío si no existe. */
    java.util.Optional<Map<String, String>> findAssignee(Target target, String email);

    String createIssue(Target target, String summary, List<String> description, String priorityId, List<String> labels);

    void comment(Target target, String issueKey, String text);

    /** true si la incidencia está en una categoría de estado "Hecho" o ya no existe. */
    boolean isDone(Target target, String issueKey);

    /** Mueve la incidencia a un estado "Hecho" si el flujo lo permite. */
    boolean close(Target target, String issueKey);
}
