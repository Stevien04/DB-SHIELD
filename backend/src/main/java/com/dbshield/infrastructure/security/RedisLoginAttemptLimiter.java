package com.dbshield.infrastructure.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Limitacion distribuida de intentos de login con Redis.
 * El script LUA realiza la lectura y reserva en una sola operacion atomica,
 * evitando que multiples peticiones simultaneas superen el limite.
 * La clave usa SHA-256 para no almacenar usuarios/IP en texto claro.
 */
@Component
@ConditionalOnProperty(prefix = "dbshield.redis", name = "enabled", havingValue = "true")
public class RedisLoginAttemptLimiter implements LoginAttemptLimiter {
    // Retorna 0 cuando se permite intentar autenticar; si esta bloqueado
    // retorna el TTL restante (en segundos, minimo 1).
    private static final String RESERVE_SCRIPT = """
        local max_attempts = tonumber(ARGV[1])
        local window_seconds = tonumber(ARGV[2])
        local lock_seconds = tonumber(ARGV[3])
        local attempts = tonumber(redis.call('GET', KEYS[1]) or '0')
        if attempts >= max_attempts then
            local remaining = redis.call('TTL', KEYS[1])
            return math.max(remaining, 1)
        end
        attempts = redis.call('INCR', KEYS[1])
        if attempts == 1 then
            redis.call('EXPIRE', KEYS[1], window_seconds)
        end
        if attempts == max_attempts then
            redis.call('EXPIRE', KEYS[1], lock_seconds)
        end
        return 0
        """;

    private final StringRedisTemplate redis;
    private final DefaultRedisScript<Long> reserveScript;
    private final int maxAttempts;
    private final int windowSeconds;
    private final int lockSeconds;

    public RedisLoginAttemptLimiter(
            StringRedisTemplate redis,
            @Value("${dbshield.redis.max-attempts:5}") int maxAttempts,
            @Value("${dbshield.redis.window-seconds:600}") int windowSeconds,
            @Value("${dbshield.redis.lock-seconds:600}") int lockSeconds) {
        if (maxAttempts < 1 || windowSeconds < 1 || lockSeconds < 1) {
            throw new IllegalArgumentException("Redis login limits must be positive");
        }
        this.redis = redis;
        this.maxAttempts = maxAttempts;
        this.windowSeconds = windowSeconds;
        this.lockSeconds = lockSeconds;
        this.reserveScript = new DefaultRedisScript<>(RESERVE_SCRIPT, Long.class);
    }

    @Override
    public long reserveAttempt(String username, String sourceAddress) {
        Long ttl = redis.execute(reserveScript, List.of(buildKey(username, sourceAddress)),
                Integer.toString(maxAttempts), Integer.toString(windowSeconds), Integer.toString(lockSeconds));
        if (ttl == null) {
            throw new IllegalStateException("Redis did not return a rate-limit decision");
        }
        return Math.max(0L, ttl);
    }

    @Override
    public void onSuccessfulLogin(String username, String sourceAddress) {
        redis.delete(buildKey(username, sourceAddress));
    }

    static String buildKey(String username, String sourceAddress) {
        String identity = (username == null ? "" : username.trim().toLowerCase(Locale.ROOT));
        String source = sourceAddress == null ? "" : sourceAddress.trim();
        String material = identity + "\u0000" + source;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8));
            return "dbshield:auth:attempts:" + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
