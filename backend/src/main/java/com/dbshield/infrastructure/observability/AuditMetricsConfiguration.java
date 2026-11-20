package com.dbshield.infrastructure.observability;

import com.dbshield.infrastructure.adapter.out.persistence.AuditLogRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Configuration;

/** Metrica de auditorias realmente persistidas, no un contador simulado. */
@Configuration
public class AuditMetricsConfiguration {
    public AuditMetricsConfiguration(MeterRegistry registry, AuditLogRepository auditLogs) {
        Gauge.builder("dbshield.audit.records", auditLogs, repository -> {
            try {
                return repository.count();
            } catch (Exception unavailable) {
                return Double.NaN;
            }
        })
        .description("Cantidad de registros de auditoria persistidos")
        .register(registry);
    }
}
