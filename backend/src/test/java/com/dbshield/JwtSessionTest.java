package com.dbshield;

import com.dbshield.infrastructure.security.JwtService;
import com.dbshield.infrastructure.security.SessionRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class JwtSessionTest {
    @Test void jwtHasJtiAndIsRejectedAfterRevocation() {
        SessionRegistry registry = mock(SessionRegistry.class);
        JwtService jwt = new JwtService(registry);
        ReflectionTestUtils.setField(jwt, "secret", "0123456789abcdefghijklmnopqrstuvwxyz0123456789abcdefghijklmnopqrstuvwxyz");
        ReflectionTestUtils.setField(jwt, "expirationMs", 60000L);
        String token = jwt.generateToken("ana", "USER");
        verify(registry).create(eq("ana"), anyString(), anyLong(), anyLong());
        when(registry.isActive(eq("ana"), anyString())).thenReturn(true);
        assertEquals("ana", jwt.verifiedUsername(token));
        assertFalse(jwt.sessionId(token).isBlank());
        when(registry.isActive(eq("ana"), anyString())).thenReturn(false);
        assertThrows(IllegalArgumentException.class, () -> jwt.verifiedUsername(token));
    }
    @Test void invalidTokenFailsSignatureVerification() {
        JwtService jwt = new JwtService(mock(SessionRegistry.class));
        ReflectionTestUtils.setField(jwt, "secret", "0123456789abcdefghijklmnopqrstuvwxyz0123456789abcdefghijklmnopqrstuvwxyz");
        assertThrows(RuntimeException.class, () -> jwt.verifiedUsername("not-a-jwt"));
    }
    @Test void redisErrorPreventsIssuingAccessToken() {
        SessionRegistry registry = mock(SessionRegistry.class);
        doThrow(new IllegalStateException("redis down")).when(registry)
            .create(anyString(), anyString(), anyLong(), anyLong());
        JwtService jwt = new JwtService(registry);
        ReflectionTestUtils.setField(jwt, "secret", "0123456789abcdefghijklmnopqrstuvwxyz0123456789abcdefghijklmnopqrstuvwxyz");
        assertThrows(IllegalStateException.class, () -> jwt.generateToken("ana", "USER"));
    }
}
