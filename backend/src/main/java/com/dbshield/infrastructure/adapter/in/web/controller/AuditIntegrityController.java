package com.dbshield.infrastructure.adapter.in.web.controller;
import com.dbshield.infrastructure.adapter.out.audit.AuditIntegrityService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
@RestController @RequestMapping("/api/v1/audit-log") @RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN_DBA')")
public class AuditIntegrityController {
    private final AuditIntegrityService integrity;
    @GetMapping("/integrity") public Map<String,Object> integrity() { return integrity.verify(); }
}
