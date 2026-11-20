package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.security.SessionStoreUnavailableException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import java.util.Map;

@RestControllerAdvice
public class SessionErrors {
    @ExceptionHandler(SessionStoreUnavailableException.class)
    public ResponseEntity<Map<String,String>> unavailable(SessionStoreUnavailableException cause) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(Map.of("message", "La gestión de sesiones está temporalmente indisponible."));
    }
}
