package com.dbshield.infrastructure.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReportPanelServiceTest {
    static Map<String, Object> b(String at, String base, String cat) {
        return Map.of("fecha_hora", at, "conexion", base, "regla", "TAUTOLOGIA_OR", "categoria", cat, "origen", "1.2.3.4");
    }

    @Test @SuppressWarnings("unchecked")
    void agregaPorDiaCategoriaBaseYHoraEnHoraDeLima() {
        ReportService reports = mock(ReportService.class);
        // 2026-11-10T03:00Z = 2026-11-09 22:00 en Lima (cuenta como "hoy" el 9 de noviembre).
        when(reports.bloqueos("ana")).thenReturn(List.of(
            b("2026-11-10T03:00:00Z", "tienda", "Inyección SQL"),
            b("2026-11-09T15:00:00Z", "tienda", "Inyección SQL"),
            b("2026-11-05T12:00:00Z", "ventas", "Escritura peligrosa"),
            b("2026-10-30T12:00:00Z", "ventas", "Escritura peligrosa"),
            b("2026-08-01T12:00:00Z", "ventas", "Otros")));
        when(reports.conexiones("ana")).thenReturn(List.of(
            Map.of("protegida_por_proxy", true), Map.of("protegida_por_proxy", false)));
        when(reports.cuarentena("ana")).thenReturn(List.of(Map.of("en_cuarentena", true), Map.of("en_cuarentena", false)));
        var service = new ReportPanelService(reports);
        service.setToday(() -> LocalDate.of(2026, 11, 9));

        Map<String, Object> out = service.panel("ana");
        Map<String, Object> k = (Map<String, Object>) out.get("kpis");
        assertEquals(2L, k.get("ataques_hoy"));
        assertEquals(3L, k.get("ataques_7_dias"));
        assertEquals(1L, k.get("ataques_7_dias_anterior"));
        assertEquals(2, k.get("bases_total"));
        assertEquals(1L, k.get("bases_protegidas"));
        assertEquals(1L, k.get("en_cuarentena"));

        var dias = (List<Map<String, Object>>) out.get("por_dia");
        assertEquals(14, dias.size());
        assertEquals("2026-11-09", dias.get(13).get("fecha"));
        assertEquals(2L, dias.get(13).get("total"));

        var cats = (List<Map<String, Object>>) out.get("por_categoria");
        assertEquals("Inyección SQL", cats.get(0).get("nombre"));      // agosto queda fuera del ranking de 30 días
        assertEquals(2, cats.size());
        var horas = (List<Long>) out.get("por_hora");
        assertEquals(1L, horas.get(22));
        assertEquals(1L, horas.get(10));
        assertEquals(5, ((List<?>) out.get("ultimos")).size());
    }

    @Test void sinDatosDevuelveCeros() {
        ReportService reports = mock(ReportService.class);
        when(reports.bloqueos("x")).thenReturn(List.of());
        when(reports.conexiones("x")).thenReturn(List.of());
        when(reports.cuarentena("x")).thenReturn(List.of());
        Map<String, Object> out = new ReportPanelService(reports).panel("x");
        assertEquals(14, ((List<?>) out.get("por_dia")).size());
        assertTrue(((List<?>) out.get("por_categoria")).isEmpty());
    }
}
