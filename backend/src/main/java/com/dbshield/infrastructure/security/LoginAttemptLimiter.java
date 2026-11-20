package com.dbshield.infrastructure.security;

/**
 * Puerta de entrada para controlar intentos de acceso sin acoplar
 * el controlador HTTP directamente al cliente Redis.
 */
public interface LoginAttemptLimiter {
    /**
     * Reserva de forma atomica un intento ANTES de autenticar.
     * @return 0 si se permite, o segundos de espera si esta bloqueado.
     */
    long reserveAttempt(String username, String sourceAddress);

    /** Borra el contador cuando la autenticacion fue correcta. */
    void onSuccessfulLogin(String username, String sourceAddress);
}
