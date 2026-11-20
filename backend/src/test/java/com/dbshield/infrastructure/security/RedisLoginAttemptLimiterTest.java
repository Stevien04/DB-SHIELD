package com.dbshield.infrastructure.security;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RedisLoginAttemptLimiterTest {
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final RedisLoginAttemptLimiter limiter = new RedisLoginAttemptLimiter(redis, 5, 600, 600);

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void reservesAttemptsAtomicallyWithLuaAndHashedKeys() {
        when(redis.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString()))
                .thenReturn(0L);
        assertEquals(0L, limiter.reserveAttempt("ALICE@Example.com", "172.18.0.3"));
        ArgumentCaptor<List> keys = ArgumentCaptor.forClass(List.class);
        verify(redis).execute(any(RedisScript.class), keys.capture(), eq("5"), eq("600"), eq("600"));
        String key = (String) keys.getValue().get(0);
        assertTrue(key.matches("dbshield:auth:attempts:[0-9a-f]{64}"));
        assertFalse(key.contains("alice"));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void propagatesRemainingBlockTime() {
        when(redis.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString()))
                .thenReturn(427L);
        assertEquals(427L, limiter.reserveAttempt("alice", "172.18.0.3"));
    }

    @Test
    void hashNormalizesUsernameAndIsolatedPerSource() {
        String first = RedisLoginAttemptLimiter.buildKey(" ALICE@Example.com ", "172.18.0.3");
        assertEquals(first, RedisLoginAttemptLimiter.buildKey("alice@example.com", "172.18.0.3"));
        assertNotEquals(first, RedisLoginAttemptLimiter.buildKey("alice@example.com", "172.18.0.4"));
        assertNotEquals(first, RedisLoginAttemptLimiter.buildKey("bob@example.com", "172.18.0.3"));
    }

    @Test
    void clearsAttemptCountAfterSuccessfulLogin() {
        limiter.onSuccessfulLogin("ALICE", "172.18.0.3");
        verify(redis).delete(RedisLoginAttemptLimiter.buildKey("alice", "172.18.0.3"));
    }

    @Test
    void rejectsInvalidSecuritySettingsAndMissingRedisDecision() {
        assertThrows(IllegalArgumentException.class, () -> new RedisLoginAttemptLimiter(redis, 0, 600, 600));
        assertThrows(IllegalArgumentException.class, () -> new RedisLoginAttemptLimiter(redis, 5, 0, 600));
        assertThrows(IllegalStateException.class, () -> limiter.reserveAttempt("alice", "172.18.0.3"));
    }
}
