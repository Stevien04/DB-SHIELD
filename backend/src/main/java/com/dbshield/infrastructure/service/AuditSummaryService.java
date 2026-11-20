package com.dbshield.infrastructure.service;

import com.dbshield.infrastructure.adapter.out.persistence.AuditLogRepository;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import java.io.Serializable;

@Service
@RequiredArgsConstructor
public class AuditSummaryService {
    private final AuditLogRepository audits;
    private final MeterRegistry metrics;

    /** DTO sin datos personales; serializable por el cache Redis predeterminado. */
    public record AuditSummary(long totalRecords, long loginEvents, long googleLoginEvents,
                               long calculatedAtEpochMs) implements Serializable {
        private static final long serialVersionUID = 1L;
    }

    @Cacheable(cacheNames = "audit-summary", key = "'global'", sync = true)
    public AuditSummary getSummary() {
        AuditSummary summary = new AuditSummary(audits.count(), audits.countByAction("LOGIN"),
                audits.countByAction("GOOGLE_LOGIN"), System.currentTimeMillis());
        metrics.counter("dbshield.cache.audit_summary.db_reads").increment();
        return summary;
    }
}
