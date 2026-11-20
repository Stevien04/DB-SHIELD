package com.dbshield.infrastructure.config;

import java.util.List;

/** Nombres y TTL de las caches de aplicación, compartidos por Redis y Caffeine. */
public final class CacheNames {
    public static final String AUDIT_SUMMARY = "audit-summary";
    public static final List<String> ALL = List.of(AUDIT_SUMMARY);
    public static final long TTL_SECONDS = 30;

    private CacheNames() { }
}
