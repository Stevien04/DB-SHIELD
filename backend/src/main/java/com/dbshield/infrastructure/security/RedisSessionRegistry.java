package com.dbshield.infrastructure.security;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** One bounded hash per exact account. No separate index can become orphaned. */
@Component
@ConditionalOnProperty(prefix="dbshield.redis", name="enabled", havingValue="true")
public class RedisSessionRegistry implements SessionRegistry {
    private final StringRedisTemplate redis;
    private final DefaultRedisScript<Long> createScript = script("session-create", Long.class);
    private final DefaultRedisScript<Long> activeScript = script("session-active", Long.class);
    @SuppressWarnings("rawtypes")
    private final DefaultRedisScript<List> listScript = script("session-list", List.class);

    public RedisSessionRegistry(StringRedisTemplate redis) { this.redis = redis; }

    private static <T> DefaultRedisScript<T> script(String name, Class<T> type) {
        DefaultRedisScript<T> result = new DefaultRedisScript<>();
        result.setLocation(new ClassPathResource("redis/" + name + ".lua"));
        result.setResultType(type);
        return result;
    }
    static String key(String username) {
        try {
            return "dbshield:session:v2:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(username.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    @Override public void create(String username, String id, long issued, long expiry) {
        try {
            Long result = redis.execute(createScript, List.of(key(username)), id,
                Long.toString(issued), Long.toString(expiry));
            if (result == null || result != 1L) throw new IllegalStateException("Sesión vencida o límite de 100 sesiones alcanzado");
        } catch (RuntimeException error) { throw unavailable(error); }
    }
    @Override public boolean isActive(String username, String id) {
        try { return Long.valueOf(1).equals(redis.execute(activeScript, List.of(key(username)), id)); }
        catch (RuntimeException error) { throw unavailable(error); }
    }
    @Override public void revoke(String username, String id) {
        try { redis.opsForHash().delete(key(username), id); }
        catch (RuntimeException error) { throw unavailable(error); }
    }
    @Override public void revokeAll(String username) {
        // DEL and the create script are atomic: a new login is either before or after logout-all.
        try { redis.delete(key(username)); }
        catch (RuntimeException error) { throw unavailable(error); }
    }
    @Override public List<SessionView> list(String username) {
        try {
            List<?> values = redis.execute(listScript, List.of(key(username)));
            List<SessionView> result = new ArrayList<>();
            if (values != null) for (int i=0; i<values.size(); i+=2) {
                String[] times = values.get(i+1).toString().split(":");
                result.add(new SessionView(values.get(i).toString(), Long.parseLong(times[0]), Long.parseLong(times[1])));
            }
            result.sort((a,b) -> Long.compare(b.issuedAtEpochMs(), a.issuedAtEpochMs()));
            return result;
        } catch (RuntimeException error) { throw unavailable(error); }
    }
    private SessionStoreUnavailableException unavailable(RuntimeException error) {
        return new SessionStoreUnavailableException("La gestión de sesiones Redis no está disponible", error);
    }
}
