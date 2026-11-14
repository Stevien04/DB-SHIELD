package com.dbshield.infrastructure.adapter.in.web.controller;
import com.dbshield.infrastructure.adapter.out.persistence.AuditLogRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.AuditLogEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequestMapping("/api/v1/audit-log") @RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN_DBA')")
public class AuditHistoryController {
    private final AuditLogRepository audits;
    @GetMapping("/page")
    public Map<String,Object> page(@RequestParam(defaultValue="0") int page,
        @RequestParam(defaultValue="50") int size, @RequestParam(required=false) String username,
        @RequestParam(required=false) String action) {
        if (page < 0 || size < 1 || size > 200 || page > 100000)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,"Paginación inválida");
        Specification<AuditLogEntity> spec = (root,q,cb) -> cb.conjunction();
        if (username != null && !username.isBlank()) spec = spec.and((root,q,cb) -> cb.equal(root.get("username"),username));
        if (action != null && !action.isBlank()) spec = spec.and((root,q,cb) -> cb.equal(root.get("action"),action));
        var result=audits.findAll(spec,PageRequest.of(page,size,Sort.by(Sort.Direction.DESC,"id")));
        return Map.of("content",result.getContent(),"totalElements",result.getTotalElements(),
            "totalPages",result.getTotalPages(),"number",result.getNumber(),"size",result.getSize());
    }
}
