package com.dbshield.infrastructure.security;

/** Impide emitir tokens y autenticar peticiones cuando falla el almacén de sesiones. */
public class SessionStoreUnavailableException extends RuntimeException {
    public SessionStoreUnavailableException(String message, Throwable cause) { super(message, cause); }
}
