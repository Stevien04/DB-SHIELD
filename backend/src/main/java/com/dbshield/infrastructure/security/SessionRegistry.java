package com.dbshield.infrastructure.security;

import java.util.List;

/** Puerto para sesiones JWT revocables. Redis en Docker; memoria en desarrollo local. */
public interface SessionRegistry {
    record SessionView(String id, long issuedAtEpochMs, long expiresAtEpochMs) { }
    void create(String username, String sessionId, long issuedAtEpochMs, long expiresAtEpochMs);
    boolean isActive(String username, String sessionId);
    void revoke(String username, String sessionId);
    void revokeAll(String username);
    List<SessionView> list(String username);
}
