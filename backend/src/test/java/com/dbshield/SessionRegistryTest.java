package com.dbshield;

import com.dbshield.infrastructure.security.LocalSessionRegistry;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SessionRegistryTest {
    @Test void createsListsAndRevokesOnlyOwnSessions() {
        LocalSessionRegistry sessions = new LocalSessionRegistry();
        long now = System.currentTimeMillis();
        sessions.create("ana", "one", now, now + 10000);
        sessions.create("ana", "two", now, now + 10000);
        sessions.create("Bob", "three", now, now + 10000);
        assertTrue(sessions.isActive("ana", "one"));
        assertFalse(sessions.isActive("Ana", "one"));
        assertFalse(sessions.isActive("bob", "one"));
        assertEquals(2, sessions.list("ana").size());
        sessions.revoke("bob", "one");
        assertTrue(sessions.isActive("ana", "one"));
        sessions.revoke("ana", "one");
        assertFalse(sessions.isActive("ana", "one"));
        sessions.revokeAll("ana");
        assertTrue(sessions.list("ana").isEmpty());
        assertTrue(sessions.isActive("Bob", "three"));
    }
    @Test void expiredSessionIsInvalidAndCannotBeListed() {
        LocalSessionRegistry sessions = new LocalSessionRegistry();
        sessions.create("ana", "expired", 1L, 2L);
        assertFalse(sessions.isActive("ana", "expired"));
        assertTrue(sessions.list("ana").isEmpty());
    }
}
