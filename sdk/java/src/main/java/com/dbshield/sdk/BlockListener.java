package com.dbshield.sdk;

/** Recibe cada consulta que incumple una regla (por ejemplo para métricas o auditoría propia). */
@FunctionalInterface
public interface BlockListener {
    void onBlocked(BlockedQuery query);

    /** Por defecto: una línea de log con la regla y el contexto, sin SQL. */
    BlockListener LOG = query -> {
        AppContext c = query.context();
        System.getLogger("com.dbshield.sdk").log(System.Logger.Level.WARNING,
                "DB-Shield {0} una consulta. Regla: {1}; motor: {2}; usuario: {3}; ip: {4}; ruta: {5}",
                query.blocked() ? "bloqueó" : "detectó", query.rule(), query.engine(),
                c == null ? "-" : c.user(), c == null ? "-" : c.ip(), c == null ? "-" : c.route());
    };
}
