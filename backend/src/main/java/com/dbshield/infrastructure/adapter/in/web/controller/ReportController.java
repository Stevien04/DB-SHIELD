package com.dbshield.infrastructure.adapter.in.web.controller;

import com.dbshield.infrastructure.service.IntegrationKeyService;
import com.dbshield.infrastructure.service.ReportService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * API de análisis para Power BI (u otra herramienta BI). Solo GET, solo lectura,
 * autenticada con una clave de REPORTES (prefijo dbr_) enviada en X-API-Key.
 */
@RestController @RequestMapping("/api/v1/reports") @RequiredArgsConstructor @Slf4j
public class ReportController {
    private final IntegrationKeyService keys;
    private final ReportService reports;

    private ResponseEntity<List<Map<String, Object>>> serve(String key, String name, Function<String, List<Map<String, Object>>> source) {
        String owner = keys.authenticateReports(key);
        long start = System.nanoTime();
        List<Map<String, Object>> rows = source.apply(owner);
        log.info("reporte={} usuario={} filas={} ms={}", name, owner, rows.size(), (System.nanoTime() - start) / 1_000_000);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows);
    }

    @GetMapping("/conexiones")
    public ResponseEntity<List<Map<String, Object>>> conexiones(@RequestHeader(value = "X-API-Key", required = false) String key) {
        return serve(key, "conexiones", reports::conexiones);
    }
    @GetMapping("/bloqueos")
    public ResponseEntity<List<Map<String, Object>>> bloqueos(@RequestHeader(value = "X-API-Key", required = false) String key) {
        return serve(key, "bloqueos", reports::bloqueos);
    }
    @GetMapping("/resumen-diario")
    public ResponseEntity<List<Map<String, Object>>> resumenDiario(@RequestHeader(value = "X-API-Key", required = false) String key) {
        return serve(key, "resumen-diario", reports::resumenDiario);
    }
    @GetMapping("/actividad")
    public ResponseEntity<List<Map<String, Object>>> actividad(@RequestHeader(value = "X-API-Key", required = false) String key) {
        return serve(key, "actividad", reports::actividad);
    }
    @GetMapping("/cuarentena")
    public ResponseEntity<List<Map<String, Object>>> cuarentena(@RequestHeader(value = "X-API-Key", required = false) String key) {
        return serve(key, "cuarentena", reports::cuarentena);
    }
}
