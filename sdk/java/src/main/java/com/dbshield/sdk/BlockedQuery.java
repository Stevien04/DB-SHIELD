package com.dbshield.sdk;

/**
 * Aviso de una consulta que incumple una regla. Nunca incluye el SQL, igual que los
 * eventos del agente: solo la regla, el motor y el contexto declarado.
 *
 * @param blocked {@code true} si el SDK la detuvo (modo BLOCK), {@code false} si solo la detectó.
 */
public record BlockedQuery(String rule, Engine engine, AppContext context, boolean blocked) {}
