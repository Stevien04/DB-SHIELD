package com.dbshield.application.port.out;

import java.util.List;

/** Detecta fallas operativas de las bases de un usuario (conectividad, proxy, certificados). */
public interface OperationalHealthPort {
    /** severity: CRITICA, ALTA o MEDIA. key identifica la falla de forma estable para abrir/cerrar su ticket. */
    record Issue(String key, String severity, String title, List<String> details) {}

    List<Issue> check(String owner);
}
