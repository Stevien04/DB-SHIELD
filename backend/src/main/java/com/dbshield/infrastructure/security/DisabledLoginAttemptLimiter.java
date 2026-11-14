package com.dbshield.infrastructure.security;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Modo desarrollo: conserva el acceso local sin necesitar servidor Redis. */
@Component
@ConditionalOnProperty(prefix = "dbshield.redis", name = "enabled", havingValue = "false", matchIfMissing = true)
public class DisabledLoginAttemptLimiter implements LoginAttemptLimiter {
    @Override public long reserveAttempt(String username, String sourceAddress) { return 0; }
    @Override public void onSuccessfulLogin(String username, String sourceAddress) { }
}
