package com.dbshield.infrastructure.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class JwtService {
    private final SessionRegistry sessions;
    @Value("${jwt.secret}") private String secret;
    @Value("${jwt.expiration-ms:86400000}") private long expirationMs;

    private SecretKey getSigningKey() {
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }
    private Claims claims(String token) {
        return Jwts.parser().verifyWith(getSigningKey()).build()
                .parseSignedClaims(token).getPayload();
    }
    public String verifiedUsername(String token) {
        Claims claims = claims(token);
        String username = claims.getSubject();
        String id = claims.getId();
        if (username == null || username.isBlank() || id == null || id.isBlank()
                || !sessions.isActive(username, id)) {
            throw new IllegalArgumentException("La sesión ha expirado o fue revocada");
        }
        return username;
    }
    public String sessionId(String token) {
        Claims claims = claims(token);
        String username = claims.getSubject();
        String id = claims.getId();
        if (username == null || id == null || !sessions.isActive(username, id)) {
            throw new IllegalArgumentException("La sesión no está activa");
        }
        return id;
    }
    public String generateToken(String username, String role) {
        long issued = System.currentTimeMillis();
        long expires = issued + expirationMs;
        String id = UUID.randomUUID().toString();
        String token = Jwts.builder().id(id).subject(username).claim("role", role)
                .issuedAt(new Date(issued)).expiration(new Date(expires))
                .signWith(getSigningKey()).compact();
        sessions.create(username, id, issued, expires);
        return token;
    }
}
