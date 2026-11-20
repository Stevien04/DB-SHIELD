package com.dbshield.infrastructure.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import java.time.Duration;
import java.util.HashSet;

@Configuration
@EnableCaching
@ConditionalOnProperty(prefix = "dbshield.redis", name = "enabled", havingValue = "true")
public class RedisCacheConfig {
    @Bean
    public RedisCacheManager cacheManager(RedisConnectionFactory factory) {
        return RedisCacheManager.builder(factory)
                .cacheDefaults(RedisCacheConfiguration.defaultCacheConfig()
                        .entryTtl(Duration.ofSeconds(CacheNames.TTL_SECONDS))
                        .disableCachingNullValues()
                        .computePrefixWith(name -> "dbshield:cache:v1:" + name + ":"))
                // Caches creadas al arrancar para que Micrometer publique cache.gets (hit/miss).
                .initialCacheNames(new HashSet<>(CacheNames.ALL))
                .enableStatistics()
                .build();
    }
}
