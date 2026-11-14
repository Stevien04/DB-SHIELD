package com.dbshield.infrastructure.adapter.in.web.controller;
import com.dbshield.infrastructure.adapter.out.audit.AuditUnavailableException;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
@RestControllerAdvice
public class AuditErrors {
    @ExceptionHandler(AuditUnavailableException.class)
    public ResponseEntity<?> unavailable(AuditUnavailableException error) {
        return ResponseEntity.status(503).body(Map.of("message","No se pudo confirmar la auditoría. Revisa el estado antes de repetir una operación."));
    }
}
