package com.dbshield.sdk;

import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Logger;
import javax.sql.DataSource;

/**
 * Envuelve cualquier {@link DataSource} JDBC (Hikari, el de Spring, el del driver). Antes
 * de enviar cada consulta:
 * <ol>
 *   <li>la revisa con el núcleo Rust (según el {@link Mode});</li>
 *   <li>le antepone el comentario con el usuario, la IP y la ruta de
 *       {@link DbShieldContext#current()}, que el agente y la extensión registran en la alerta.</li>
 * </ol>
 * En las sentencias preparadas se revisa la plantilla con {@code ?}: los valores de los
 * parámetros son datos y no pueden cambiar la consulta.
 *
 * <pre>
 * DataSource ds = DbShieldDataSource.wrap(hikari).mode(Mode.BLOCK).build();
 * </pre>
 */
public final class DbShieldDataSource implements DataSource {
    private static final Set<String> STATEMENT_SQL_METHODS =
            Set.of("execute", "executeQuery", "executeUpdate", "executeLargeUpdate", "addBatch");
    private static final Set<String> CONNECTION_SQL_METHODS = Set.of("prepareStatement", "prepareCall");
    /** Los drivers solo reconocen {@code {call ...}} al inicio, así que ahí no va el comentario. */
    private static final String PREPARE_CALL = "prepareCall";

    private final DataSource target;
    private final Mode mode;
    private final boolean addContext;
    private final BlockListener listener;
    private final Engine fixedEngine;
    private volatile Engine detectedEngine;
    private volatile boolean detected;

    private DbShieldDataSource(Builder builder) {
        this.target = builder.target;
        this.addContext = builder.addContext;
        this.listener = builder.listener;
        this.fixedEngine = builder.engine;
        if (builder.mode != Mode.OFF && !SqlInspector.available()) {
            if (builder.requireNative) {
                throw new IllegalStateException(
                        "DB-Shield: no se pudo cargar la librería nativa y require-native está activo",
                        SqlInspector.loadError());
            }
            System.getLogger("com.dbshield.sdk").log(System.Logger.Level.WARNING,
                    "DB-Shield: librería nativa no disponible en esta plataforma ({0}); "
                            + "el SDK solo añadirá el contexto y la revisión queda en el agente.",
                    String.valueOf(SqlInspector.loadError()));
            this.mode = Mode.OFF;
        } else {
            this.mode = builder.mode;
        }
    }

    public static Builder wrap(DataSource target) {
        return new Builder(target);
    }

    public DataSource getTarget() {
        return target;
    }

    public Mode getMode() {
        return mode;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrapConnection(target.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrapConnection(target.getConnection(username, password));
    }

    /** Revisa la consulta y le añade el contexto. Público para integraciones propias. */
    public String process(String sql, Engine engine) throws SQLException {
        return process(sql, engine, addContext);
    }

    private String process(String sql, Engine engine, boolean addContext) throws SQLException {
        if (sql == null) {
            return null;
        }
        AppContext context = DbShieldContext.current();
        if (mode != Mode.OFF && engine != null) {
            Decision decision = SqlInspector.inspect(JdbcSql.normalize(sql, engine), engine);
            if (!decision.allowed()) {
                boolean block = mode == Mode.BLOCK;
                try {
                    listener.onBlocked(new BlockedQuery(decision.rule(), engine, context, block));
                } catch (RuntimeException ignored) {
                    // Un listener que falla no debe cambiar la decisión.
                }
                if (block) {
                    throw new SqlBlockedException(decision.rule());
                }
            }
        }
        if (addContext && context != null && !context.isEmpty()) {
            String prefix = ContextComment.render(context);
            return prefix.isEmpty() ? sql : prefix + sql;
        }
        return sql;
    }

    private Engine engineFor(Connection connection) {
        if (fixedEngine != null) {
            return fixedEngine;
        }
        if (!detected) {
            try {
                DatabaseMetaData meta = connection.getMetaData();
                detectedEngine = Engine.fromProduct(meta.getDatabaseProductName(), meta.getDatabaseProductVersion());
            } catch (SQLException e) {
                detectedEngine = null;
            }
            detected = true;
        }
        return detectedEngine;
    }

    private Connection wrapConnection(Connection connection) {
        Engine engine = engineFor(connection);
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, new ConnectionHandler(connection, engine));
    }

    private final class ConnectionHandler implements InvocationHandler {
        private final Connection delegate;
        private final Engine engine;

        ConnectionHandler(Connection delegate, Engine engine) {
            this.delegate = delegate;
            this.engine = engine;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            switch (name) {
                case "equals":
                    return proxy == args[0];
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "toString":
                    return "DbShield[" + delegate + "]";
                case "unwrap":
                    return ((Class<?>) args[0]).isInstance(delegate) ? delegate : delegate.unwrap((Class<?>) args[0]);
                case "isWrapperFor":
                    return ((Class<?>) args[0]).isInstance(delegate) || delegate.isWrapperFor((Class<?>) args[0]);
                default:
                    break;
            }
            if (CONNECTION_SQL_METHODS.contains(name) && args != null && args[0] instanceof String sql) {
                args[0] = process(sql, engine, addContext && !PREPARE_CALL.equals(name));
            }
            Object result = call(delegate, method, args);
            if (result instanceof Statement statement && Statement.class.isAssignableFrom(method.getReturnType())) {
                return Proxy.newProxyInstance(Connection.class.getClassLoader(),
                        new Class<?>[] {method.getReturnType()}, new StatementHandler(statement, (Connection) proxy, engine));
            }
            return result;
        }
    }

    private final class StatementHandler implements InvocationHandler {
        private final Statement delegate;
        private final Connection connection;
        private final Engine engine;

        StatementHandler(Statement delegate, Connection connection, Engine engine) {
            this.delegate = delegate;
            this.connection = connection;
            this.engine = engine;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            switch (name) {
                case "equals":
                    return proxy == args[0];
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "toString":
                    return "DbShield[" + delegate + "]";
                case "getConnection":
                    return connection;
                case "unwrap":
                    return ((Class<?>) args[0]).isInstance(delegate) ? delegate : delegate.unwrap((Class<?>) args[0]);
                case "isWrapperFor":
                    return ((Class<?>) args[0]).isInstance(delegate) || delegate.isWrapperFor((Class<?>) args[0]);
                default:
                    break;
            }
            if (STATEMENT_SQL_METHODS.contains(name) && args != null && args.length > 0 && args[0] instanceof String sql) {
                args[0] = process(sql, engine);
            }
            return call(delegate, method, args);
        }
    }

    private static Object call(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    // --- DataSource ---

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return target.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        target.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        target.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return target.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return target.getParentLogger();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) return iface.cast(this);
        if (iface.isInstance(target)) return iface.cast(target);
        return target.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || iface.isInstance(target) || target.isWrapperFor(iface);
    }

    public static final class Builder {
        private final DataSource target;
        private Mode mode = Mode.BLOCK;
        private Engine engine;
        private boolean addContext = true;
        private boolean requireNative;
        private BlockListener listener = BlockListener.LOG;

        private Builder(DataSource target) {
            this.target = Objects.requireNonNull(target, "target");
        }

        public Builder mode(Mode mode) {
            this.mode = Objects.requireNonNull(mode);
            return this;
        }

        /** Motor fijo; si no se indica se detecta con los metadatos de la primera conexión. */
        public Builder engine(Engine engine) {
            this.engine = engine;
            return this;
        }

        public Builder addContext(boolean addContext) {
            this.addContext = addContext;
            return this;
        }

        /** Falla al construir si la librería nativa no carga (en lugar de quedar solo con contexto). */
        public Builder requireNative(boolean requireNative) {
            this.requireNative = requireNative;
            return this;
        }

        public Builder listener(BlockListener listener) {
            this.listener = Objects.requireNonNull(listener);
            return this;
        }

        public DbShieldDataSource build() {
            return new DbShieldDataSource(this);
        }
    }
}
