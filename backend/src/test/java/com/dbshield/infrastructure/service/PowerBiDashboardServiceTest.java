package com.dbshield.infrastructure.service;

import com.dbshield.application.port.out.AuditPort;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PowerBiDashboardServiceTest {
    static final String R = "0b6e5f2a-1c3d-4e5f-8a9b-0c1d2e3f4a5b", C = "11111111-2222-3333-4444-555555555555";

    @Test void aceptaEnlaceDeInsercionYLoNormaliza() {
        String url = PowerBiDashboardService.normalizeEmbedUrl("https://app.powerbi.com/reportEmbed?reportId=" + R.toUpperCase() + "&autoAuth=true&ctid=" + C + "&extra=algo&filter=Tabla/col%20eq%201");
        assertEquals("https://app.powerbi.com/reportEmbed?reportId=" + R + "&ctid=" + C + "&autoAuth=true", url);
    }
    @Test void aceptaCodigoIframeCompleto() {
        String html = "<iframe title=\"x\" width=\"1140\" src=\"https://app.powerbi.com/reportEmbed?reportId=" + R + "&amp;autoAuth=true&amp;ctid=" + C + "\" frameborder=\"0\" allowFullScreen=\"true\"></iframe>";
        assertTrue(PowerBiDashboardService.normalizeEmbedUrl(html).startsWith("https://app.powerbi.com/reportEmbed?reportId=" + R));
    }
    @Test void conservaGrupoYPagina() {
        String url = PowerBiDashboardService.normalizeEmbedUrl("https://app.fabric.microsoft.com/reportEmbed?reportId=" + R + "&groupId=" + C + "&pageName=ReportSection1");
        assertEquals("https://app.fabric.microsoft.com/reportEmbed?reportId=" + R + "&groupId=" + C + "&pageName=ReportSection1&autoAuth=true", url);
    }
    @Test void rechazaPublicarEnLaWeb() {
        var e = assertThrows(ResponseStatusException.class, () -> PowerBiDashboardService.normalizeEmbedUrl("https://app.powerbi.com/view?r=eyJrIjoiYWJj"));
        assertTrue(e.getReason().contains("Publicar en la web"));
    }
    @Test void rechazaOtrosDominiosYEsquemas() {
        for (String bad : new String[]{
                "http://app.powerbi.com/reportEmbed?reportId=" + R,
                "https://app.powerbi.com.evil.com/reportEmbed?reportId=" + R,
                "https://evil.com/reportEmbed?reportId=" + R,
                "https://user@app.powerbi.com/reportEmbed?reportId=" + R,
                "https://app.powerbi.com:8443/reportEmbed?reportId=" + R,
                "javascript:alert(1)",
                "https://app.powerbi.com/reportEmbed?reportId=" + R + "&x=<script>",
                "https://app.powerbi.com/reportEmbed?reportId=no-es-guid",
                "https://app.powerbi.com/groups/me/reports/" + R,
                ""})
            assertThrows(ResponseStatusException.class, () -> PowerBiDashboardService.normalizeEmbedUrl(bad), bad);
    }
    @Test void limitaInformesPorUsuarioYAudita() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AuditPort audit = mock(AuditPort.class);
        var service = new PowerBiDashboardService(jdbc, audit);
        when(jdbc.queryForObject(startsWith("SELECT COUNT"), eq(Integer.class), any())).thenReturn(PowerBiDashboardService.MAX_POR_USUARIO);
        assertThrows(ResponseStatusException.class, () -> service.create("ana", "Mi informe", "https://app.powerbi.com/reportEmbed?reportId=" + R));
        when(jdbc.queryForObject(startsWith("SELECT COUNT"), eq(Integer.class), any())).thenReturn(0);
        when(jdbc.queryForObject(startsWith("INSERT"), eq(Long.class), any(), any(), any())).thenReturn(7L);
        assertEquals(7L, service.create("ana", " Mi informe ", "https://app.powerbi.com/reportEmbed?reportId=" + R).get("id"));
        verify(audit).logAdminAction(eq("ana"), eq("POWERBI_DASHBOARD_ADDED"), contains("Mi informe"));
    }
    @Test void soloBorraLosPropios() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        var service = new PowerBiDashboardService(jdbc, mock(AuditPort.class));
        when(jdbc.update(startsWith("DELETE"), eq(5L), eq("ana"))).thenReturn(0);
        assertThrows(ResponseStatusException.class, () -> service.delete("ana", 5L));
    }
}
