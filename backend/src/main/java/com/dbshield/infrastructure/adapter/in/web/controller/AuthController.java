package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.adapter.in.web.dto.AuthResponse;
import com.dbshield.infrastructure.adapter.in.web.dto.LoginRequest;
import com.dbshield.infrastructure.adapter.in.web.dto.RegisterRequest;
import com.dbshield.infrastructure.adapter.out.persistence.UserRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.UserEntity;
import com.dbshield.infrastructure.security.JwtService;
import com.dbshield.infrastructure.security.LoginAttemptLimiter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import com.dbshield.application.port.out.AuditPort;
import com.dbshield.application.port.out.SecurityAlertPort;
import com.dbshield.infrastructure.observability.SecurityAlertFactory;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {
    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private static final Logger log = LoggerFactory.getLogger(AuthController.class);
    private final AuditPort auditPort;
    private final LoginAttemptLimiter loginAttemptLimiter;
    private final MeterRegistry meterRegistry;
    private final SecurityAlertPort securityAlerts;

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody(required = false) LoginRequest request,
                                   HttpServletRequest httpRequest) {
        if (request == null || request.getUsername() == null || request.getUsername().isBlank()
                || request.getPassword() == null || request.getPassword().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Usuario y contraseña requeridos."));
        }

        // No confiamos en cabeceras X-Forwarded-For recibidas desde Internet:
        // la direccion remota se combina con el identificador en la clave Redis.
        final String sourceAddress = httpRequest.getRemoteAddr();
        final String username = request.getUsername().trim();
        try {
            long retryAfterSeconds = loginAttemptLimiter.reserveAttempt(username, sourceAddress);
            if (retryAfterSeconds > 0) {
                countLogin("blocked");
                securityAlerts.notify(SecurityAlertFactory.loginLocked(
                        username.length() > 120 ? username.substring(0, 120) : username, sourceAddress, retryAfterSeconds));
                return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                        .header(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds))
                        .body(Map.of("message", "Demasiados intentos de acceso. Intenta nuevamente más tarde.",
                                "retryAfterSeconds", retryAfterSeconds));
            }
        } catch (RuntimeException redisUnavailable) {
            // Fallar de manera cerrada: si Redis se cae, no se puede evadir el bloqueo.
            log.error("El limitador Redis no esta disponible; se suspende el login temporalmente", redisUnavailable);
            countLogin("unavailable");
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("message", "Servicio de inicio de sesión temporalmente no disponible."));
        }

        if (username.toUpperCase(java.util.Locale.ROOT).contains("OR 1=1")
                || username.toUpperCase(java.util.Locale.ROOT).contains("SELECT ")
                || username.contains("'") || request.getPassword().contains("'")) {
            countLogin("rejected");
            securityAlerts.notify(SecurityAlertFactory.loginInjection(
                    username.length() > 120 ? username.substring(0, 120) : username, sourceAddress));
            return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).body(Map.of("message", "THREAT_DETECTED"));
        }

        final Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(username, request.getPassword()));
        } catch (AuthenticationException invalidCredentials) {
            auditPort.logAdminAction(username.length() > 255 ? username.substring(0,255) : username, "LOGIN_FAILED", "Credenciales inválidas");
            countLogin("invalid");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Credenciales inválidas"));
        }

        // La validacion fue correcta: el historial de fallos se reinicia.
        try {
            loginAttemptLimiter.onSuccessfulLogin(username, sourceAddress);
        } catch (RuntimeException redisUnavailable) {
            // No invalidar un login ya autenticado por un error al limpiar el contador.
            log.warn("No se pudo limpiar el contador Redis tras un login correcto", redisUnavailable);
        }
        String role = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .findFirst().orElse("USER");
        auditPort.logAdminAction(authentication.getName(), "LOGIN", "Credenciales verificadas; se solicita sesión");
        String token = jwtService.generateToken(authentication.getName(), role);
        countLogin("success");
        return ResponseEntity.ok(new AuthResponse(token, role));
    }

    private void countLogin(String result) {
        // Etiquetas de cardinalidad fija: nunca incluyen usuario ni direccion IP.
        meterRegistry.counter("dbshield.auth.logins", "result", result).increment();
    }

    @PostMapping("/register")
    public ResponseEntity<?> register(@RequestBody RegisterRequest request) {
        if (userRepository.findByUsername(request.getEmail()).isPresent()) {
            return ResponseEntity.badRequest().body(Map.of("message", "El correo ya esta registrado."));
        }

        UserEntity newUser = new UserEntity();
        newUser.setUsername(request.getEmail()); // username acts as email
        newUser.setPassword(passwordEncoder.encode(request.getPassword()));
        newUser.setFullName(request.getFullName());
        newUser.setCountry(request.getCountry());
        newUser.setCity(request.getCity());
        newUser.setPhone(request.getPhone());
        newUser.setRole("USER"); // Default role
        newUser.setActive(true);

        auditPort.logAdminAction(newUser.getUsername(), "REGISTER_PRE", "Solicitud de creación de cuenta");
        userRepository.save(newUser);

        String token = jwtService.generateToken(newUser.getUsername(), newUser.getRole());
        return ResponseEntity.ok(new AuthResponse(token, newUser.getRole()));
    }

}
