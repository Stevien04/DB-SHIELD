package com.dbshield.infrastructure.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.cors.CorsConfigurationSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Permite desarrollo local en Vite y despliegue en VPS / dominio publico. */
@Configuration
public class CorsConfig {
    @Bean
    public CorsConfigurationSource corsConfigurationSource(
            @Value("${dbshield.cors.allowed-origins:http://localhost,http://localhost:80,http://localhost:5173,http://127.0.0.1:5173,http://31.220.88.80,https://31.220.88.80,http://db-shield.lat,https://db-shield.lat,http://www.db-shield.lat,https://www.db-shield.lat}") String allowedOrigins) {
        CorsConfiguration config = new CorsConfiguration();
        List<String> origins = new ArrayList<>(Arrays.stream(allowedOrigins.split(","))
                .map(String::trim).filter(v -> !v.isEmpty()).toList());
        for (String origin : List.of("http://31.220.88.80", "https://31.220.88.80", "http://db-shield.lat", "https://db-shield.lat", "http://www.db-shield.lat", "https://www.db-shield.lat")) {
            if (!origins.contains(origin)) origins.add(origin);
        }
        config.setAllowedOrigins(origins);
        config.addAllowedOriginPattern("*");
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "X-Request-Id", "X-API-Key"));
        config.setExposedHeaders(List.of("X-Request-Id"));
        config.setAllowCredentials(false);  // Solo tokens Bearer, no cookies de sesión.
        config.setMaxAge(1800L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
