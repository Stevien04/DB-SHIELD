package com.dbshield.infrastructure.observability;

import com.dbshield.domain.model.SecurityAlert;
import com.dbshield.domain.model.SecurityAlert.Severity;
import com.dbshield.infrastructure.adapter.out.persistence.entity.ProxyHistoryEvent;

import java.time.Instant;
import java.util.Map;

/** Construye las alertas de seguridad que DB-Shield envía a herramientas externas. */
public final class SecurityAlertFactory {

    /** Descripción legible de las reglas (dbshield-core; antes sql-proxy/policy.py). */
    static final Map<String, String> PROXY_RULES = Map.ofEntries(
            Map.entry("CONSULTA_DEMASIADO_GRANDE", "Consulta demasiado grande (posible ataque de denegación)"),
            Map.entry("SQL_INVALIDO", "SQL inválido o imposible de analizar"),
            Map.entry("OPERACION_NO_PERMITIDA", "Operación no permitida (DROP, TRUNCATE, ALTER u otra)"),
            Map.entry("ESCRITURA_SIN_FILTRO", "UPDATE/DELETE sin WHERE: afectaría toda la tabla"),
            Map.entry("ESCRITURA_CATALOGO_NO_PERMITIDA", "Intento de modificar tablas del sistema"),
            Map.entry("CREACION_NO_PERMITIDA", "Creación de tablas no permitida (SELECT INTO)"),
            Map.entry("UNION_NO_PERMITIDO", "UNION no permitido (técnica típica de inyección SQL)"),
            Map.entry("TAUTOLOGIA_OR", "Condición siempre verdadera (OR 1=1): inyección SQL"),
            Map.entry("FUNCION_PELIGROSA", "Uso de una función peligrosa del servidor"),
            Map.entry("CAMBIO_SEGURIDAD_NO_PERMITIDO", "Intento de cambiar permisos o configuración de seguridad"),
            Map.entry("LECTURA_MASIVA", "Lectura masiva de datos: posible extracción (exfiltración)"),
            Map.entry("CONEXION_DIRECTA", "Conexión directa a la base sin pasar por DB-Shield"));

    private SecurityAlertFactory() {}

    public static SecurityAlert proxyBlocked(ProxyHistoryEvent event, String connectionName) {
        String rule = event.getRule() == null ? "" : event.getRule();
        return SecurityAlert.builder("PROXY_BLOCKED", Severity.CRITICAL, "Consulta bloqueada por el proxy")
                .detail("Conexión", connectionName)
                .detail("Base de datos", event.getDatabaseName())
                .detail("Usuario de BD", event.getDatabaseUser())
                .detail("Origen", event.getOrigin())
                .detail("Usuario de la aplicación", event.getAppUser())
                .detail("IP del cliente", event.getClientIp())
                .detail("Ruta", event.getAppRoute())
                .detail("Motor", event.getEngine())
                .detail("Regla", rule)
                .detail("Motivo", PROXY_RULES.getOrDefault(rule, "Consulta rechazada por la política de seguridad"))
                .detail("Acción", "La consulta NO llegó a la base de datos")
                .occurredAt(event.getTimestamp())
                .dedupKey("PROXY_BLOCKED|" + event.getConnectionId() + "|" + event.getDatabaseUser() + "|" + rule)
                .connectionId(event.getConnectionId())
                .build();
    }

    /** Consulta peligrosa que se dejó pasar (modo detección) o lectura masiva ya ejecutada. */
    public static SecurityAlert proxyDetected(ProxyHistoryEvent event, String connectionName) {
        String rule = event.getRule() == null ? "" : event.getRule();
        return SecurityAlert.builder("PROXY_DETECTED", Severity.WARNING, "Actividad sospechosa detectada en la base")
                .detail("Conexión", connectionName)
                .detail("Base de datos", event.getDatabaseName())
                .detail("Usuario de BD", event.getDatabaseUser())
                .detail("Origen", event.getOrigin())
                .detail("Usuario de la aplicación", event.getAppUser())
                .detail("IP del cliente", event.getClientIp())
                .detail("Operación", event.getOperation())
                .detail("Tablas", event.getTableNames())
                .detail("Filas", event.getRowCount() == null ? null : String.valueOf(event.getRowCount()))
                .detail("Regla", rule)
                .detail("Motivo", PROXY_RULES.getOrDefault(rule, "Actividad fuera de la política de seguridad"))
                .detail("Acción", "La consulta SÍ se ejecutó (modo detección o lectura ya realizada): revisa el acceso")
                .occurredAt(event.getTimestamp())
                .dedupKey("PROXY_DETECTED|" + event.getConnectionId() + "|" + event.getDatabaseUser() + "|" + rule)
                .connectionId(event.getConnectionId())
                .build();
    }

    /**
     * Hallazgo en los logs del proveedor: algo se ejecutó en la base sin pasar por DB-Shield
     * (consulta que el agente habría bloqueado o conexión desde un origen ajeno).
     */
    public static SecurityAlert providerLog(ProxyHistoryEvent event, String connectionName) {
        String rule = event.getRule() == null ? "" : event.getRule();
        return SecurityAlert.builder("PROVIDER_LOG", Severity.CRITICAL, "Actividad fuera de DB-Shield (logs del proveedor)")
                .detail("Conexión", connectionName)
                .detail("Base de datos", event.getDatabaseName())
                .detail("Usuario de BD", event.getDatabaseUser())
                .detail("Origen", event.getOrigin())
                .detail("Motor", event.getEngine())
                .detail("Regla", rule)
                .detail("Motivo", PROXY_RULES.getOrDefault(rule, "Actividad fuera de la política de seguridad"))
                .detail("Acción", "Ya se ejecutó en la base: alguien llega sin pasar por DB-Shield. "
                        + "Revisa las reglas de red del proveedor y las credenciales de ese usuario")
                .occurredAt(event.getTimestamp())
                .dedupKey("PROVIDER_LOG|" + event.getConnectionId() + "|" + event.getDatabaseUser() + "|" + event.getOrigin() + "|" + rule)
                .connectionId(event.getConnectionId())
                .build();
    }

    /** Registro aislado en cuarentena: incidente de la base, dirigido a sus responsables. */
    public static SecurityAlert quarantined(com.dbshield.domain.model.Threat threat, String connectionName) {
        return SecurityAlert.builder("QUARANTINE", Severity.WARNING, "Registro sospechoso en cuarentena")
                .detail("Conexión", connectionName)
                .detail("Tabla", threat.getTableName())
                .detail("Registro", threat.getRecordPk())
                .detail("Amenaza", threat.getThreatType())
                .detail("Acción", "Revisa DB-Shield → Cuarentena y elige Restaurar o Depurar")
                .occurredAt(Instant.now())
                .dedupKey("QUARANTINE|" + threat.getClientDatabaseId() + "|" + threat.getRecordPk())
                .connectionId(threat.getClientDatabaseId())
                .build();
    }

    public static SecurityAlert loginInjection(String username, String sourceAddress) {
        return SecurityAlert.builder("LOGIN_SQL_INJECTION", Severity.CRITICAL, "Intento de inyección SQL en el login")
                .detail("Usuario ingresado", username)
                .detail("Origen", sourceAddress)
                .detail("Acción", "Acceso rechazado (HTTP 406)")
                .occurredAt(Instant.now())
                .dedupKey("LOGIN_SQL_INJECTION|" + sourceAddress)
                .build();
    }

    public static SecurityAlert loginLocked(String username, String sourceAddress, long retryAfterSeconds) {
        return SecurityAlert.builder("LOGIN_BRUTE_FORCE", Severity.WARNING, "Posible ataque de fuerza bruta")
                .detail("Cuenta", username)
                .detail("Origen", sourceAddress)
                .detail("Acción", "Acceso bloqueado temporalmente por demasiados intentos")
                .detail("Desbloqueo en", Math.max(1, retryAfterSeconds / 60) + " min aprox.")
                .occurredAt(Instant.now())
                .dedupKey("LOGIN_BRUTE_FORCE|" + username + "|" + sourceAddress)
                // Cuenta atacada (no el atacante). El enrutador solo la usa si existe exactamente.
                .subjectUser(username)
                .build();
    }
}
