package com.dbshield.infrastructure.adapter.out.audit;
public class AuditUnavailableException extends RuntimeException {
    public AuditUnavailableException(Throwable cause) { super("No se pudo confirmar el registro de auditoría", cause); }
}
