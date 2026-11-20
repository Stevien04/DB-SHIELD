package com.dbshield.infrastructure.service;

import com.dbshield.application.port.in.ThreatManageUseCase;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReportServiceTest {
    @TempDir Path dir;
    ThreatManageUseCase threats = mock(ThreatManageUseCase.class);
    ReportService service = spy(new ReportService(mock(JdbcTemplate.class), new ObjectMapper(), mock(DatabaseAccessService.class), threats));

    // Conexión 4 (externa con proxy propio) pertenece al usuario; la 9 es de otro usuario.
    List<ReportService.Connection> mine = List.of(new ReportService.Connection(4, "ana", "defaultdb", "POSTGRES", true, "aiven.io", 25060, 15432));

    void events(String... lines) throws Exception {
        Files.writeString(dir.resolve("blocked.jsonl"), String.join("\n", lines) + "\n");
        ReflectionTestUtils.setField(service, "eventsDir", dir.toString());
        doReturn(mine).when(service).connections("ana");
    }

    @Test void onlyReturnsBlocksOfOwnConnections() throws Exception {
        events("{\"id\":\"a\",\"database\":\"defaultdb\",\"connectionId\":4,\"rule\":\"TAUTOLOGIA_OR\",\"username\":\"avnadmin\",\"origin\":\"10.0.0.1\",\"timestamp\":\"2026-11-09T10:15:00+00:00\"}",
               "{\"id\":\"b\",\"database\":\"defaultdb\",\"connectionId\":9,\"rule\":\"UNION_NO_PERMITIDO\",\"username\":\"x\",\"origin\":\"10.0.0.2\",\"timestamp\":\"2026-11-09T11:00:00+00:00\"}",
               "linea incompleta {");
        var rows = service.bloqueos("ana");
        assertEquals(1, rows.size());
        assertEquals("a", rows.get(0).get("evento_id"));
        assertEquals("Inyección SQL", rows.get(0).get("categoria"));
        assertEquals(10, rows.get(0).get("hora"));
        assertFalse(rows.get(0).containsKey("query"), "Nunca se expone SQL");
    }

    @Test void dailySummaryGroupsByDateConnectionAndRule() throws Exception {
        String e = "{\"id\":\"%s\",\"database\":\"defaultdb\",\"connectionId\":4,\"rule\":\"%s\",\"timestamp\":\"2026-11-0%sT10:00:00+00:00\"}";
        events(e.formatted("1", "TAUTOLOGIA_OR", "8"), e.formatted("2", "TAUTOLOGIA_OR", "8"), e.formatted("3", "ESCRITURA_SIN_FILTRO", "9"));
        var rows = service.resumenDiario("ana");
        assertEquals(2, rows.size());
        assertEquals(2L, rows.get(0).get("total"));
        assertEquals("Escritura peligrosa", rows.get(1).get("categoria"));
    }

    @Test void eventFileIsCachedUntilItChanges() throws Exception {
        events("{\"id\":\"1\",\"database\":\"defaultdb\",\"connectionId\":4,\"rule\":\"TAUTOLOGIA_OR\",\"timestamp\":\"2026-11-09T10:00:00+00:00\"}");
        var first = service.readEvents();
        assertSame(first, service.readEvents(), "Sin cambios en el archivo se reutiliza la caché");
        Files.writeString(dir.resolve("blocked.jsonl"), "{\"id\":\"2\"}\n{\"id\":\"3\"}\n", StandardOpenOption.APPEND);
        assertEquals(3, service.readEvents().size());
    }

    @Test void quarantineFailureDoesNotBreakReport() {
        when(threats.listThreats("ana")).thenThrow(new RuntimeException("base caída"));
        assertEquals(List.of(), service.cuarentena("ana"));
    }

    @Test void reportKeysCannotBeQueryKeysAndViceVersa() {
        var keys = new IntegrationKeyService(mock(JdbcTemplate.class), mock(DatabaseAccessService.class));
        String queryKey = "dbs_" + "A".repeat(43), reportKey = "dbr_" + "A".repeat(43);
        assertThrows(ResponseStatusException.class, () -> keys.authenticateReports(queryKey));
        assertThrows(ResponseStatusException.class, () -> keys.authenticate(reportKey, 4));
    }
}
