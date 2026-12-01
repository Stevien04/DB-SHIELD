package com.dbshield.infrastructure.adapter.out.jdbc;
import com.dbshield.domain.model.ClientDatabase;
import com.dbshield.domain.model.DbType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

@Component
public class SelectedDatabaseConnection {
    private final ClientConnectionPools pools;

    /** {@code pools} puede ser {@code null} (pruebas): entonces todas las conexiones son nuevas. */
    public SelectedDatabaseConnection(ClientConnectionPools pools) {
        this.pools = pools;
    }

    @Value("${DBSHIELD_PUBLIC_HOST:}") private String publicHost = "";
    @Value("${DBSHIELD_INTERNAL_HOST:}") private String internalHost = "";
    @Value("${DBSHIELD_PROXY_HOST:}") private String proxyHost = "";

    /** Conexión reutilizable (pool) para el SQL del propio backend. */
    public Connection open(ClientDatabase db) throws SQLException {
        return open(db, true, true);
    }
    /** Conexión nueva y aislada, para SQL escrito por una persona: no comparte sesión con nada. */
    public Connection openIsolated(ClientDatabase db) throws SQLException {
        return open(db, true, false);
    }
    /** Conexión nueva directa al proveedor (sin agente), para verificar credenciales y TLS. */
    public Connection openDirect(ClientDatabase db) throws SQLException {
        return open(db, false, false);
    }
    private Connection open(ClientDatabase db, boolean useProxy, boolean pooled) throws SQLException {
        String host = db.getHost();
        int port = db.getPort();
        boolean externalProxy = useProxy && db.getProxyPort() != null && !proxyHost.isBlank();
        if (externalProxy) { host = proxyHost; port = db.getProxyPort(); }
        // Alias explícito del PostgreSQL del propio despliegue; conserva nombre y credenciales seleccionados.
        if (!externalProxy && !internalHost.isBlank() && db.getDbType() == DbType.POSTGRES && db.getPort() == 5432
                && (host.equals("localhost") || host.equals("127.0.0.1") || (!publicHost.isBlank() && host.equals(publicHost)))) host = internalHost;
        String url = (db.getDbType() == DbType.POSTGRES ? "jdbc:postgresql://" : "jdbc:mysql://")
            + host + ":" + port + "/" + db.getDbName();
        Properties properties = new Properties();
        properties.setProperty("user", db.getUsername());
        properties.setProperty("password", db.getEncryptedPassword());
        properties.setProperty("connectTimeout", db.getDbType() == DbType.POSTGRES ? "5" : "5000");
        properties.setProperty("socketTimeout", db.getDbType() == DbType.POSTGRES ? "15" : "15000");
        properties.setProperty("ApplicationName", "DB-Shield DAM");
        if (externalProxy) properties.setProperty("sslmode", "disable"); // Canal interno Docker; el proxy verifica TLS hacia el proveedor.
        else if (db.isSslEnabled()) {
            if (db.getDbType() != DbType.POSTGRES) throw new SQLException("SSL importado solo está disponible para PostgreSQL.");
            properties.setProperty("sslmode", "verify-full");
            properties.setProperty("sslfactory", "com.dbshield.infrastructure.security.ImportedCaSslFactory");
            if (db.getSslCaPem() != null) properties.setProperty("dbshield.ssl.ca", db.getSslCaPem());
        }
        if (pooled && pools != null && db.getId() != null) return pools.borrow("db" + db.getId() + (externalProxy ? "-proxy" : ""), url, properties);
        return DriverManager.getConnection(url, properties);
    }
}
