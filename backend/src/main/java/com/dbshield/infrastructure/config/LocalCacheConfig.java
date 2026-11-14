package com.dbshield.infrastructure.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.time.Duration;

/**
 * Cache en memoria (Caffeine) usada cuando Redis está deshabilitado: ejecución local
 * y pruebas. Mismo TTL de 30 s que la cache Redis para que el comportamiento sea igual.
 * Registra estadísticas (aciertos/fallos) que Micrometer expone como cache.gets.
 */
@Configuration
@EnableCaching
@ConditionalOnProperty(prefix = "dbshield.redis", name = "enabled", havingValue = "false", matchIfMissing = true)
public class LocalCacheConfig {
    @Bean
    public CacheManager cacheManager() {
        CaffeineCacheManager manager = new CaffeineCacheManager(CacheNames.ALL.toArray(String[]::new));
        manager.setCaffeine(Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(CacheNames.TTL_SECONDS))
                .maximumSize(1_000)
                .recordStats());
        manager.setAllowNullValues(false);
        return manager;
    }
}
