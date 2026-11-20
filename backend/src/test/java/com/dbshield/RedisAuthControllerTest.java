package com.dbshield;

import com.dbshield.application.port.out.AuditPort;
import com.dbshield.application.port.out.SecurityAlertPort;
import com.dbshield.domain.model.SecurityAlert;
import com.dbshield.infrastructure.adapter.in.web.controller.AuthController;
import com.dbshield.infrastructure.adapter.in.web.dto.LoginRequest;
import com.dbshield.infrastructure.adapter.out.persistence.UserRepository;
import com.dbshield.infrastructure.security.JwtService;
import com.dbshield.infrastructure.security.LoginAttemptLimiter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.http.ResponseEntity;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RedisAuthControllerTest {
    private final AuthenticationManager manager = mock(AuthenticationManager.class);
    private final JwtService tokens = mock(JwtService.class);
    private final UserRepository users = mock(UserRepository.class);
    private final PasswordEncoder passwords = mock(PasswordEncoder.class);
    private final AuditPort audit = mock(AuditPort.class);
    private final LoginAttemptLimiter limiter = mock(LoginAttemptLimiter.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final SecurityAlertPort alerts = mock(SecurityAlertPort.class);
    private final AuthController controller = new AuthController(
            manager, tokens, users, passwords, audit, limiter, metrics, alerts);
    private final MockHttpServletRequest servletRequest = new MockHttpServletRequest();

    private static LoginRequest request(String username, String password) {
        LoginRequest req = new LoginRequest();
        req.setUsername(username);
        req.setPassword(password);
        return req;
    }

    @BeforeEach
    void configureClient() {
        servletRequest.setRemoteAddr("10.0.0.8");
    }

    @Test
    void blockedBeforeAuthenticationAndReturnsRetryAfter() {
        when(limiter.reserveAttempt("alice", "10.0.0.8")).thenReturn(125L);
        ResponseEntity<?> result = controller.login(request("alice", "wrong"), servletRequest);
        assertEquals(429, result.getStatusCode().value());
        assertEquals("125", result.getHeaders().getFirst("Retry-After"));
        verifyNoInteractions(manager, tokens);
        assertEquals(1.0, metrics.get("dbshield.auth.logins").tag("result", "blocked").counter().count());
        verify(alerts).notify(argThat(a -> a.type().equals("LOGIN_BRUTE_FORCE")
                && a.severity() == SecurityAlert.Severity.WARNING && a.details().get("Origen").equals("10.0.0.8")));
    }

    @Test
    void sqlInjectionInLoginRaisesCriticalAlertWithoutCheckingPassword() {
        ResponseEntity<?> result = controller.login(request("x' OR 1=1 --", "secret"), servletRequest);
        assertEquals(406, result.getStatusCode().value());
        verifyNoInteractions(manager, tokens);
        verify(alerts).notify(argThat(a -> a.type().equals("LOGIN_SQL_INJECTION")
                && a.severity() == SecurityAlert.Severity.CRITICAL && !a.details().containsValue("secret")));
    }

    @Test
    void invalidCredentialsCountTowardsLimitWithoutClearing() {
        when(manager.authenticate(any())).thenThrow(new BadCredentialsException("bad"));
        ResponseEntity<?> result = controller.login(request("alice", "wrong"), servletRequest);
        assertEquals(401, result.getStatusCode().value());
        verify(limiter).reserveAttempt("alice", "10.0.0.8");
        verify(limiter, never()).onSuccessfulLogin(anyString(), anyString());
        assertEquals(1.0, metrics.get("dbshield.auth.logins").tag("result", "invalid").counter().count());
    }

    @Test
    void successfulLoginResetsCounterAndCreatesJwt() {
        when(manager.authenticate(any())).thenReturn(new UsernamePasswordAuthenticationToken(
                "alice", "", List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        when(tokens.generateToken("alice", "ROLE_USER")).thenReturn("jwt-token");
        ResponseEntity<?> result = controller.login(request("alice", "correct"), servletRequest);
        assertEquals(200, result.getStatusCode().value());
        verify(limiter).onSuccessfulLogin("alice", "10.0.0.8");
        verify(tokens).generateToken("alice", "ROLE_USER");
        assertEquals(1.0, metrics.get("dbshield.auth.logins").tag("result", "success").counter().count());
        verifyNoInteractions(alerts);
    }

    @Test
    void unavailableRedisFailsClosedWithoutCheckingPassword() {
        when(limiter.reserveAttempt("alice", "10.0.0.8"))
                .thenThrow(new IllegalStateException("redis unavailable"));
        ResponseEntity<?> result = controller.login(request("alice", "correct"), servletRequest);
        assertEquals(503, result.getStatusCode().value());
        verifyNoInteractions(manager, tokens);
    }

    @Test
    void malformedLoginIsRejectedWithoutCallingRedis() {
        assertEquals(400, controller.login(request("", "password"), servletRequest).getStatusCode().value());
        assertEquals(400, controller.login(request("alice", null), servletRequest).getStatusCode().value());
        verifyNoInteractions(limiter, manager);
    }
}
