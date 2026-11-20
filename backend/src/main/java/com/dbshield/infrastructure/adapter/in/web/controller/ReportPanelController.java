package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.service.ReportPanelService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.Map;

/** Reporte genérico de la página "Reportes". Requiere sesión JWT; los datos se filtran por el usuario. */
@RestController @RequestMapping("/api/v1/report-panel") @RequiredArgsConstructor
public class ReportPanelController {
    private final ReportPanelService panel;
    @GetMapping public ResponseEntity<Map<String, Object>> get(Principal user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(panel.panel(user.getName()));
    }
}
