package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.application.port.out.AuditPort;
import com.dbshield.infrastructure.observability.InMemoryLogAppender;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

/** Logs recientes y estado de la caché para el panel de Observabilidad (solo ADMIN_DBA). */
@RestController
@RequestMapping("/api/v1/admin/observability")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN_DBA')")
public class ObservabilityController {
    private final MeterRegistry metrics;
    private final CacheManager caches;
    private final AuditPort audit;

    @GetMapping("/logs")
    public Map<String, Object> logs(@RequestParam(defaultValue = "INFO") String level,
                                    @RequestParam(required = false) String q,
                                    @RequestParam(defaultValue = "200") int limit) {
        if (limit < 1 || limit > InMemoryLogAppender.CAPACITY)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit debe estar entre 1 y " + InMemoryLogAppender.CAPACITY);
        if (q != null && q.length() > 200)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Texto de búsqueda demasiado largo");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("entries", InMemoryLogAppender.recent(level, q, limit));
        result.put("countsByLevel", InMemoryLogAppender.countsByLevel());
        result.put("buffered", InMemoryLogAppender.buffered());
        result.put("capacity", InMemoryLogAppender.CAPACITY);
        return result;
    }

    @GetMapping("/cache")
    public Map<String, Object> cache() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (String name : caches.getCacheNames()) {
            double hits = gets(name, "hit");
            double misses = gets(name, "miss");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", name);
            item.put("hits", (long) hits);
            item.put("misses", (long) misses);
            item.put("hitRatio", hits + misses == 0 ? null : hits / (hits + misses));
            var puts = metrics.find("cache.puts").tag("cache", name).functionCounter();
            item.put("puts", puts == null ? null : (long) puts.count());
            var evictions = metrics.find("cache.evictions").tag("cache", name).functionCounter();
            item.put("evictions", evictions == null ? null : (long) evictions.count());
            list.add(item);
        }
        var dbReads = metrics.find("dbshield.cache.audit_summary.db_reads").counter();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("provider", caches.getClass().getSimpleName().replace("CacheManager", ""));
        result.put("ttlSeconds", com.dbshield.infrastructure.config.CacheNames.TTL_SECONDS);
        result.put("caches", list);
        result.put("auditSummaryDatabaseReads", dbReads == null ? 0 : (long) dbReads.count());
        return result;
    }

    @DeleteMapping("/cache/{name}")
    public ResponseEntity<Void> evict(@PathVariable String name, Authentication authentication) {
        var cache = caches.getCacheNames().contains(name) ? caches.getCache(name) : null;
        if (cache == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Caché inexistente");
        audit.logAdminAction(authentication.getName(), "CACHE_EVICT_PRE", "Vaciado manual de la caché " + name);
        cache.clear();
        return ResponseEntity.noContent().build();
    }

    private double gets(String cache, String result) {
        double total = 0;
        for (var counter : metrics.find("cache.gets").tag("cache", cache).tag("result", result).meters()) {
            if (counter instanceof FunctionCounter fc) total += fc.count();
            else if (counter instanceof io.micrometer.core.instrument.Counter c) total += c.count();
        }
        return total;
    }
}
