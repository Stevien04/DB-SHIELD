package com.dbshield.sdk;

/** Qué hace el SDK cuando el núcleo encuentra una regla incumplida. */
public enum Mode {
    /** Lanza {@link SqlBlockedException}: la consulta nunca llega a la base. */
    BLOCK,
    /** Avisa al {@link BlockListener} y deja pasar la consulta (el agente decide). */
    DETECT,
    /** No revisa; solo añade el contexto. */
    OFF
}
