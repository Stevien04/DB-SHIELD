package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.service.AuditSummaryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** Endpoint con permisos ADMIN_DBA heredados de SecurityConfig. */
@RestController
@RequestMapping("/api/v1/audit-log/summary")
@RequiredArgsConstructor
public class AuditSummaryController {
    private final AuditSummaryService summaries;
    @GetMapping
    public AuditSummaryService.AuditSummary summary() {
        return summaries.getSummary();
    }
}
