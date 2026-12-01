package com.dbshield.sdk;

/**
 * Contexto de la petición actual, por hilo. En Spring Boot lo llena el filtro del SDK;
 * en otras aplicaciones se abre a mano:
 * <pre>
 * try (var scope = DbShieldContext.open(usuario, ipReal, "/buscar")) {
 *     repositorio.buscar(...);
 * }
 * </pre>
 * Como es por hilo, el trabajo enviado a otros hilos ({@code @Async}, executors) debe
 * envolverse con {@link #wrap(Runnable)}.
 */
public final class DbShieldContext {
    private static final ThreadLocal<AppContext> CURRENT = new ThreadLocal<>();

    private DbShieldContext() {}

    public static AppContext current() {
        return CURRENT.get();
    }

    public static Scope open(String user, String ip, String route) {
        return open(new AppContext(user, ip, route));
    }

    /** Fija el contexto hasta {@link Scope#close()}, que restaura el anterior. */
    public static Scope open(AppContext context) {
        AppContext previous = CURRENT.get();
        CURRENT.set(context);
        return () -> {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        };
    }

    /** Lleva el contexto actual a otro hilo. */
    public static Runnable wrap(Runnable task) {
        AppContext captured = CURRENT.get();
        return () -> {
            try (Scope ignored = open(captured)) {
                task.run();
            }
        };
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
