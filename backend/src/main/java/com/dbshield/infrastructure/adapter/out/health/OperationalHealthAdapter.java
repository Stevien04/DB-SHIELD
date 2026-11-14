package com.dbshield.infrastructure.adapter.out.health;

import com.dbshield.application.port.out.OperationalHealthPort;
import com.dbshield.domain.model.ClientDatabase;
import com.dbshield.domain.model.DbType;
import com.dbshield.infrastructure.adapter.out.jdbc.PersistentClientDatabaseAdapter;
import com.dbshield.infrastructure.adapter.out.jdbc.SelectedDatabaseConnection;
import com.dbshield.infrastructure.security.ImportedCaSslFactory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.sql.Connection;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Chequeos livianos: una conexión de prueba por base (isValid, 5 s), el latido del proxy y la vigencia de los
 * certificados CA importados. Una base solo se reporta caída tras dos chequeos fallidos seguidos.
 */
@Component @RequiredArgsConstructor
public class OperationalHealthAdapter implements OperationalHealthPort {
    static final int DIAS_AVISO_CERTIFICADO = 15;
    static final DateTimeFormatter DIA = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private final PersistentClientDatabaseAdapter databases;
    private final SelectedDatabaseConnection connector;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<Long, Integer> consecutiveFailures = new ConcurrentHashMap<>();
    @Value("${DBSHIELD_PROXY_EVENTS_DIR:}") private String eventsDir;
    @Value("${DBSHIELD_PUBLIC_HOST:}") private String publicHost;
    @Value("${DBSHIELD_INTERNAL_HOST:}") private String internalHost;

    @Override
    public List<Issue> check(String owner) {
        List<Issue> issues = new ArrayList<>();
        boolean usesProxy = false;
        for (ClientDatabase db : databases.findByUsername(owner)) {
            if (!db.isActive()) continue;
            usesProxy |= protectedByProxy(db);
            checkConnectivity(db).ifPresent(issues::add);
            issues.addAll(checkCertificates(db));
        }
        if (usesProxy) checkProxy().ifPresent(issues::add);
        return issues;
    }

    private boolean protectedByProxy(ClientDatabase db) {
        if (db.getProxyPort() != null) return true;
        String h = db.getHost() == null ? "" : db.getHost();
        return db.getDbType() == DbType.POSTGRES && db.getPort() == 5432
            && (h.equals("localhost") || h.equals("127.0.0.1") || (!publicHost.isBlank() && h.equals(publicHost)) || (!internalHost.isBlank() && h.equals(internalHost)));
    }

    private Optional<Issue> checkConnectivity(ClientDatabase db) {
        boolean ok;
        try (Connection c = connector.openDirect(db)) { ok = c.isValid(5); }
        catch (Exception error) { ok = false; }
        if (ok) { consecutiveFailures.remove(db.getId()); return Optional.empty(); }
        int failures = consecutiveFailures.merge(db.getId(), 1, Integer::sum);
        if (failures < 2) return Optional.empty();
        return Optional.of(new Issue("FALLA:CONEXION:" + db.getId(), "CRITICA", "Base inaccesible: " + db.getName(),
            List.of("DB-Shield no logra conectarse a la base \"" + db.getName() + "\" (" + db.getDbType() + ") desde hace " + failures + " chequeos seguidos (cada 5 minutos).",
                    "Revisa que el servidor esté encendido, el puerto abierto, las credenciales vigentes y, si usa SSL, el certificado del proveedor.",
                    "Mientras no haya conexión, el monitor DAM y la cuarentena de esta base no funcionan.")));
    }

    private List<Issue> checkCertificates(ClientDatabase db) {
        if (db.getSslCaPem() == null || db.getSslCaPem().isBlank()) return List.of();
        List<Issue> out = new ArrayList<>();
        try {
            for (X509Certificate cert : ImportedCaSslFactory.certificates(db.getSslCaPem())) {
                Instant notAfter = cert.getNotAfter().toInstant();
                long days = Duration.between(Instant.now(), notAfter).toDays();
                if (days > DIAS_AVISO_CERTIFICADO) continue;
                String when = DIA.format(notAfter.atZone(ZoneId.of("America/Lima")));
                out.add(new Issue("FALLA:CERTIFICADO:" + db.getId() + ":" + cert.getSerialNumber(), days < 0 ? "CRITICA" : "ALTA",
                    (days < 0 ? "Certificado CA vencido en " : "Certificado CA por vencer en ") + db.getName(),
                    List.of("El certificado CA importado para la base \"" + db.getName() + "\" " + (days < 0 ? "venció" : "vence") + " el " + when + ".",
                            "Emisor: " + cert.getSubjectX500Principal().getName(),
                            "Descarga el certificado actualizado de tu proveedor e impórtalo en DB-Shield → Bases de Datos → Editar.")));
            }
        } catch (Exception ignored) { /* Un PEM ilegible ya se rechaza al guardarlo. */ }
        return out;
    }

    private Optional<Issue> checkProxy() {
        if (eventsDir == null || eventsDir.isBlank()) return Optional.empty();
        long age;
        try {
            JsonNode status = mapper.readTree(Files.readString(Path.of(eventsDir).resolve("status.json")));
            age = Instant.now().getEpochSecond() - status.path("timestamp").asLong();
        } catch (Exception error) { age = Long.MAX_VALUE; }
        if (age < 120) return Optional.empty();
        return Optional.of(new Issue("FALLA:PROXY", "CRITICA", "Proxy SQL sin latido",
            List.of("El proxy de protección SQL de DB-Shield no reporta actividad" + (age == Long.MAX_VALUE ? "." : " desde hace " + (age / 60) + " minutos."),
                    "Mientras esté detenido, las consultas a tus bases protegidas no se inspeccionan y la API de integración rechaza solicitudes.",
                    "El administrador debe revisar el contenedor sql-proxy en el servidor.")));
    }
}
