package com.dbshield.infrastructure.security;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/** Solo para desarrollo sin Redis: no se comparte entre instancias ni persiste reinicios. */
@Component
@ConditionalOnProperty(prefix = "dbshield.redis", name = "enabled", havingValue = "false", matchIfMissing = true)
public class LocalSessionRegistry implements SessionRegistry {
    private record Entry(String username, long issued, long expiry) { }
    private final ConcurrentHashMap<String, Entry> sessions = new ConcurrentHashMap<>();
    private static String canonical(String username) { return username; }
    @Override public synchronized void create(String username, String id, long issued, long expiry) {
        sessions.entrySet().removeIf(e -> e.getValue().expiry <= System.currentTimeMillis());
        if (sessions.values().stream().filter(e -> e.username.equals(username)).count() >= 100)
            throw new SessionStoreUnavailableException("Límite de sesiones alcanzado", new IllegalStateException());
        sessions.put(id, new Entry(canonical(username), issued, expiry));
    }
    @Override public synchronized boolean isActive(String username, String id) {
        Entry value = sessions.get(id);
        if (value == null) return false;
        if (value.expiry <= System.currentTimeMillis()) { sessions.remove(id, value); return false; }
        return value.username.equals(canonical(username));
    }
    @Override public synchronized void revoke(String username, String id) {
        Entry value = sessions.get(id);
        if (value != null && value.username.equals(canonical(username))) sessions.remove(id, value);
    }
    @Override public synchronized void revokeAll(String username) {
        String user = canonical(username);
        sessions.entrySet().removeIf(e -> e.getValue().username.equals(user));
    }
    @Override public synchronized List<SessionView> list(String username) {
        List<SessionView> result = new ArrayList<>();
        for (var entry : sessions.entrySet()) {
            if (isActive(username, entry.getKey())) {
                Entry value = entry.getValue();
                result.add(new SessionView(entry.getKey(), value.issued, value.expiry));
            }
        }
        result.sort((a,b) -> Long.compare(b.issuedAtEpochMs(), a.issuedAtEpochMs()));
        return result;
    }
}
