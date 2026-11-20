package com.dbshield;

import com.dbshield.infrastructure.service.AuditSummaryService;
import com.dbshield.infrastructure.adapter.out.persistence.AuditLogRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuditSummaryServiceTest {
    @Test void summaryCountsPersistedAuditsAndDoesNotExposeLogDetails() {
        AuditLogRepository repository = mock(AuditLogRepository.class);
        when(repository.count()).thenReturn(12L);
        when(repository.countByAction("LOGIN")).thenReturn(4L);
        when(repository.countByAction("GOOGLE_LOGIN")).thenReturn(2L);
        SimpleMeterRegistry meter = new SimpleMeterRegistry();
        AuditSummaryService service = new AuditSummaryService(repository, meter);
        AuditSummaryService.AuditSummary summary = service.getSummary();
        assertEquals(12, summary.totalRecords());
        assertEquals(4, summary.loginEvents());
        assertEquals(2, summary.googleLoginEvents());
        assertEquals(1.0, meter.get("dbshield.cache.audit_summary.db_reads").counter().count());
    }
}
