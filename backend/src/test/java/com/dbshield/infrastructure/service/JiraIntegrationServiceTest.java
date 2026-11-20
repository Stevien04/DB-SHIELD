package com.dbshield.infrastructure.service;

import com.dbshield.application.port.out.AuditPort;
import com.dbshield.application.port.out.IssueTrackerPort;
import com.dbshield.application.port.out.OperationalHealthPort;
import com.dbshield.application.port.out.SecretCipherPort;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class JiraIntegrationServiceTest {
    static Map<String, Object> ev(String at, long db, String rule, String origin) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fecha_hora", at); m.put("conexion_id", db); m.put("conexion", "tienda"); m.put("regla", rule);
        m.put("categoria", "Inyección SQL"); m.put("usuario_bd", "app"); m.put("origen", origin);
        return m;
    }

    @Test void normalizaSoloSitiosDeJiraCloud() {
        assertEquals("https://grupo10.atlassian.net", JiraIntegrationService.normalizeSite("https://Grupo10.atlassian.net/jira/software/projects"));
        assertEquals("https://grupo10.atlassian.net", JiraIntegrationService.normalizeSite("grupo10.atlassian.net"));
        for (String bad : new String[]{"evil.com", "grupo10.atlassian.net.evil.com", "http://169.254.169.254", "localhost:8080", "", "a@grupo.atlassian.net", "grupo.atlassian.net:8443"})
            assertThrows(ResponseStatusException.class, () -> JiraIntegrationService.normalizeSite(bad), bad);
    }

    @Test void validaClaveDeProyecto() {
        assertEquals("SEC", JiraIntegrationService.normalizeProject(" sec "));
        assertThrows(ResponseStatusException.class, () -> JiraIntegrationService.normalizeProject("S"));
        assertThrows(ResponseStatusException.class, () -> JiraIntegrationService.normalizeProject("SEC-1"));
    }

    @Test void agrupaPorBaseReglaYOrigenSoloEventosNuevos() {
        OffsetDateTime mark = OffsetDateTime.parse("2026-11-10T04:00:00Z");
        var groups = JiraIntegrationService.groupNewAttacks(List.of(
            ev("2026-11-10T04:05:00Z", 4, "TAUTOLOGIA_OR", "1.1.1.1"),
            ev("2026-11-10T04:01:00Z", 4, "TAUTOLOGIA_OR", "1.1.1.1"),
            ev("2026-11-10T04:02:00Z", 4, "TAUTOLOGIA_OR", "2.2.2.2"),
            ev("2026-11-10T04:03:00Z", 7, "UNION_NO_PERMITIDO", "1.1.1.1"),
            ev("2026-11-10T03:59:00Z", 4, "TAUTOLOGIA_OR", "1.1.1.1"),      // anterior a la marca: ignorado
            ev("no-es-fecha", 4, "TAUTOLOGIA_OR", "1.1.1.1")), mark);
        assertEquals(3, groups.size());
        var g = groups.get("ATAQUE:4:TAUTOLOGIA_OR:1.1.1.1");
        assertEquals(2, g.times().size());
        assertEquals(OffsetDateTime.parse("2026-11-10T04:05:00Z"), g.times().getLast());
    }

    @Test void prioridadSegunCategoria() {
        assertEquals("1", JiraIntegrationService.priorityFor("Escalada / sistema"));
        assertEquals("2", JiraIntegrationService.priorityFor("Inyección SQL"));
        assertEquals("2", JiraIntegrationService.priorityFor("Escritura peligrosa"));
        assertEquals("3", JiraIntegrationService.priorityFor("Otros"));
    }

    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    ReportService reports = mock(ReportService.class);
    IssueTrackerPort jira = mock(IssueTrackerPort.class);
    OperationalHealthPort health = mock(OperationalHealthPort.class);
    JiraIntegrationService service = new JiraIntegrationService(jdbc, reports, jira, mock(SecretCipherPort.class), mock(AuditPort.class), health);
    IssueTrackerPort.Target target = new IssueTrackerPort.Target("https://g.atlassian.net", "a@b.com", "tok", "SEC", "10001", "acc-1");
    JiraIntegrationService.Config cfg = new JiraIntegrationService.Config("ana", target, true, true, true, OffsetDateTime.parse("2026-11-10T04:00:00Z"));

    @Test void creaTicketNuevoConPrioridadYEtiquetas() {
        when(reports.bloqueos("ana")).thenReturn(List.of(ev("2026-11-10T04:05:00Z", 4, "TAUTOLOGIA_OR", "1.1.1.1")));
        when(jdbc.queryForList(startsWith("SELECT clave_jira"), eq(String.class), any(), any(), any())).thenReturn(List.of());
        when(jira.createIssue(eq(target), contains("Inyección SQL bloqueado en tienda"), anyList(), eq("2"), anyList())).thenReturn("SEC-1");
        service.processAttacks(cfg);
        verify(jira).createIssue(eq(target), anyString(), anyList(), eq("2"), argThat(l -> l.contains("db-shield") && l.contains("tautologia_or")));
        verify(jdbc).update(startsWith("INSERT INTO sistema.jira_tickets"), eq("ana"), eq("SEC-1"), eq("ATAQUE"), eq("ATAQUE:4:TAUTOLOGIA_OR:1.1.1.1"), anyString(), eq(1));
        verify(jdbc).update(startsWith("UPDATE sistema.jira_config SET ultimo_evento"), eq(OffsetDateTime.parse("2026-11-10T04:05:00Z")), eq("ana"));
    }

    @Test void comentaSiElTicketSigueAbiertoEnVezDeDuplicar() {
        when(reports.bloqueos("ana")).thenReturn(List.of(ev("2026-11-10T04:05:00Z", 4, "TAUTOLOGIA_OR", "1.1.1.1"), ev("2026-11-10T04:06:00Z", 4, "TAUTOLOGIA_OR", "1.1.1.1")));
        when(jdbc.queryForList(startsWith("SELECT clave_jira"), eq(String.class), any(), any(), any())).thenReturn(List.of("SEC-1"));
        when(jira.isDone(target, "SEC-1")).thenReturn(false);
        service.processAttacks(cfg);
        verify(jira).comment(eq(target), eq("SEC-1"), startsWith("+2 bloqueo(s)"));
        verify(jira, never()).createIssue(any(), any(), any(), any(), any());
    }

    @Test void siLoCerraronEnJiraAbreUnoNuevo() {
        when(reports.bloqueos("ana")).thenReturn(List.of(ev("2026-11-10T04:05:00Z", 4, "TAUTOLOGIA_OR", "1.1.1.1")));
        when(jdbc.queryForList(startsWith("SELECT clave_jira"), eq(String.class), any(), any(), any())).thenReturn(List.of("SEC-1"));
        when(jira.isDone(target, "SEC-1")).thenReturn(true);
        when(jira.createIssue(any(), any(), any(), any(), any())).thenReturn("SEC-2");
        service.processAttacks(cfg);
        verify(jdbc).update(startsWith("UPDATE sistema.jira_tickets SET estado='CERRADO'"), eq("CERRADO_EN_JIRA"), eq("ana"), eq("SEC-1"));
        verify(jira).createIssue(any(), any(), any(), any(), any());
    }

    @Test void sinEventosNuevosNoLlamaAJira() {
        when(reports.bloqueos("ana")).thenReturn(List.of(ev("2026-11-10T03:00:00Z", 4, "TAUTOLOGIA_OR", "1.1.1.1")));
        service.processAttacks(cfg);
        verifyNoInteractions(jira);
    }

    @Test void prioridadPorSeveridad() {
        assertEquals("1", JiraIntegrationService.priorityForSeverity("CRITICA"));
        assertEquals("2", JiraIntegrationService.priorityForSeverity("ALTA"));
        assertEquals("3", JiraIntegrationService.priorityForSeverity("MEDIA"));
    }

    @Test void abreTicketPorFallaNuevaYNoDuplica() {
        when(health.check("ana")).thenReturn(List.of(
            new OperationalHealthPort.Issue("FALLA:CONEXION:4", "CRITICA", "Base inaccesible: tienda", List.of("detalle")),
            new OperationalHealthPort.Issue("FALLA:PROXY", "CRITICA", "Proxy SQL sin latido", List.of("detalle"))));
        when(jdbc.queryForList(startsWith("SELECT id,nombre,prefijo"), eq("ana"))).thenReturn(List.of());
        when(jdbc.queryForList(startsWith("SELECT clave_jira FROM sistema.jira_tickets WHERE propietario=? AND agrupacion=?"), eq(String.class), eq("ana"), eq("FALLA:CONEXION:4"))).thenReturn(List.of());
        when(jdbc.queryForList(startsWith("SELECT clave_jira FROM sistema.jira_tickets WHERE propietario=? AND agrupacion=?"), eq(String.class), eq("ana"), eq("FALLA:PROXY"))).thenReturn(List.of("SEC-9"));
        when(jdbc.queryForList(startsWith("SELECT clave_jira, agrupacion"), eq("ana"))).thenReturn(List.of(Map.of("clave_jira", "SEC-9", "agrupacion", "FALLA:PROXY")));
        when(jira.createIssue(any(), any(), any(), any(), any())).thenReturn("SEC-10");
        service.processHealth(cfg);
        verify(jira, times(1)).createIssue(eq(target), eq("[DB-Shield] Base inaccesible: tienda"), anyList(), eq("1"), argThat(l -> l.contains("falla-operativa")));
        verify(jira, never()).close(any(), any());
    }

    @Test void cierraElTicketCuandoLaFallaDesaparece() {
        when(health.check("ana")).thenReturn(List.of());
        when(jdbc.queryForList(startsWith("SELECT id,nombre,prefijo"), eq("ana"))).thenReturn(List.of());
        when(jdbc.queryForList(startsWith("SELECT clave_jira, agrupacion"), eq("ana"))).thenReturn(List.of(Map.of("clave_jira", "SEC-9", "agrupacion", "FALLA:PROXY")));
        service.processHealth(cfg);
        verify(jira).comment(eq(target), eq("SEC-9"), startsWith("DB-Shield ya no detecta"));
        verify(jira).close(target, "SEC-9");
        verify(jdbc).update(startsWith("UPDATE sistema.jira_tickets SET estado='CERRADO'"), eq("RECUPERADO"), eq("ana"), eq("SEC-9"));
    }
}
