package com.dbshield.infrastructure.notification;

import com.dbshield.application.port.out.AuditPort;
import com.dbshield.domain.model.SecurityAlert;
import com.dbshield.domain.model.Threat;
import com.dbshield.infrastructure.adapter.out.telegram.TelegramAlertAdapter;
import com.dbshield.infrastructure.adapter.out.telegram.TelegramClient;
import com.dbshield.infrastructure.adapter.out.telegram.TelegramSettings;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static com.dbshield.infrastructure.notification.TelegramLinkService.LinkResult.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Vinculación, responsables, distribución e historial sobre PostgreSQL real con la migración V15. */
class TelegramNotificationsPostgresTest {
    static EmbeddedPostgres pg;
    static JdbcTemplate jdbc;
    static long connectionId;

    final TelegramSettings settings = new TelegramSettings(true, "TOKEN", "999", "http://127.0.0.1:1", 60, true, "UTC", "DbShieldBot");
    TelegramAlertAdapter adapter;
    TelegramDirectory directory;
    NotificationHistory history;
    TelegramLinkService links;
    TelegramNotificationDispatcher dispatcher;

    @BeforeAll static void database() throws Exception {
        pg = EmbeddedPostgres.start();
        Flyway.configure().dataSource(pg.getPostgresDatabase()).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(pg.getPostgresDatabase());
        for (String u : List.of("ana", "luis", "eva"))
            jdbc.update("INSERT INTO users(username,password,role,is_active) VALUES (?,'x','USER',true)", u);
        jdbc.update("INSERT INTO sistema.conexiones_bases_datos(propietario,nombre,host,puerto,motor,usuario_conexion,contrasena_cifrada) VALUES ('ana','ventas','h',5432,'POSTGRES','u','x')");
        connectionId = jdbc.queryForObject("SELECT id FROM sistema.conexiones_bases_datos WHERE nombre='ventas'", Long.class);
    }

    @AfterAll static void stop() throws Exception { pg.close(); }

    @BeforeEach void services() {
        jdbc.update("DELETE FROM sistema.telegram_vinculos");
        jdbc.update("DELETE FROM sistema.telegram_codigos");
        jdbc.update("DELETE FROM sistema.responsables_conexion");
        jdbc.update("DELETE FROM sistema.notificaciones_historial");
        adapter = mock(TelegramAlertAdapter.class);
        directory = new TelegramDirectory(jdbc, settings);
        history = new NotificationHistory(jdbc);
        links = new TelegramLinkService(jdbc, settings, new TelegramClient(settings, new ObjectMapper()), adapter, directory, history, mock(AuditPort.class));
        dispatcher = new TelegramNotificationDispatcher(adapter, settings, directory, history);
    }

    private void link(String user, String chat) {
        assertEquals(LINKED, links.consume(links.createCode(user).code(), chat, user + "_tg", "private").result());
    }

    @Test void linkingCodeIsHashedSingleUseAndBoundToItsUser() {
        var code = links.createCode("ana");
        assertTrue(code.deepLink().startsWith("https://t.me/DbShieldBot?start="));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM sistema.telegram_codigos WHERE codigo_hash=?", Integer.class, code.code()),
                "el código no se guarda en texto plano");

        var outcome = links.consume(code.code(), "100", "ana_tg", "private");
        assertEquals(LINKED, outcome.result());
        assertEquals("ana", outcome.username(), "el chat se asocia al dueño del código, no a quien lo envía");
        assertEquals(INVALID_CODE, links.consume(code.code(), "100", "ana_tg", "private").result(), "un solo uso");
        Map<String, Object> status = links.status("ana");
        assertEquals(true, status.get("linked"));
        assertEquals("****", status.get("chat"));
        assertFalse(status.containsKey("chat_id"));
    }

    @Test void rejectsInvalidExpiredGroupAndForeignChats() {
        assertEquals(INVALID_CODE, links.consume("inventado-inventado-inventado-1234", "100", null, "private").result());
        assertEquals(INVALID_CODE, links.consume("x' OR 1=1 --", "100", null, "private").result());

        var expired = links.createCode("ana");
        jdbc.update("UPDATE sistema.telegram_codigos SET expira = CURRENT_TIMESTAMP - INTERVAL '1 minute'");
        assertEquals(INVALID_CODE, links.consume(expired.code(), "100", null, "private").result());

        var group = links.createCode("ana");
        assertEquals(NOT_PRIVATE, links.consume(group.code(), "-100200", null, "group").result());

        var older = links.createCode("luis");
        var newer = links.createCode("luis");
        assertEquals(INVALID_CODE, links.consume(older.code(), "300", null, "private").result(), "un código nuevo invalida el anterior");

        link("ana", "100");
        assertEquals(CHAT_IN_USE, links.consume(newer.code(), "100", null, "private").result(), "no se puede reutilizar el chat de otra cuenta");
        assertEquals(false, links.status("luis").get("linked"));
    }

    @Test void unlinkRemovesTheChat() {
        link("ana", "100");
        assertTrue(links.unlink("ana"));
        assertEquals(false, links.status("ana").get("linked"));
        assertFalse(links.unlink("ana"));
    }

    @Test void responsiblesIncludeOwnerAndAssignedUsersWithoutDuplicates() {
        assertTrue(directory.assign(connectionId, "luis", "admin"));
        assertFalse(directory.assign(connectionId, "luis", "admin"), "sin duplicados");
        assertFalse(directory.assign(connectionId, "ana", "admin"), "el propietario ya es responsable");
        assertThrows(IllegalArgumentException.class, () -> directory.assign(connectionId, "nadie", "admin"));
        assertEquals(List.of("ana", "luis"), directory.responsiblesOf(connectionId).stream().sorted().toList());
        assertEquals("RESPONSABLE", directory.databasesOf("luis").get(0).get("rol"));
        assertTrue(directory.unassign(connectionId, "luis"));
    }

    @Test void databaseIncidentIsDeliveredOnceToEachResponsibleAndAdmin() {
        directory.assign(connectionId, "luis", "admin");
        link("ana", "100");
        link("luis", "200");
        link("eva", "300"); // no es responsable: no debe recibir nada
        SecurityAlert alert = SecurityAlert.builder("PROXY_BLOCKED", SecurityAlert.Severity.CRITICAL, "Consulta bloqueada")
                .connectionId(connectionId).build();
        dispatcher.dispatch(alert, "evt-1");

        var captor = ArgumentCaptor.forClass(TelegramAlertAdapter.Delivery.class);
        verify(adapter, times(3)).deliver(captor.capture(), eq(alert));
        assertEquals(List.of("999", "100", "200"), captor.getAllValues().stream().map(TelegramAlertAdapter.Delivery::chatId).toList());
        assertTrue(captor.getAllValues().get(0).admin());
    }

    @Test void quarantineIsNotifiedOnlyOncePerRecord() {
        link("ana", "100");
        Threat threat = Threat.builder().clientDatabaseId(connectionId).tableName("clientes").recordPk("42").threatType("BLOB_MALWARE").isQuarantined(true).build();
        dispatcher.notifyQuarantined(List.of(threat));
        dispatcher.notifyQuarantined(List.of(threat));
        var captor = ArgumentCaptor.forClass(TelegramAlertAdapter.Delivery.class);
        verify(adapter, times(1)).deliver(captor.capture(), any());
        assertEquals("100", captor.getValue().chatId());
        assertEquals("CUARENTENA:" + connectionId + ":42", captor.getValue().eventId());
    }

    @Test void deliveryErrorsNeverReachTheCaller() {
        link("ana", "100");
        doThrow(new RuntimeException("caído")).when(adapter).deliver(any(), any());
        SecurityAlert alert = SecurityAlert.builder("LOGIN_BRUTE_FORCE", SecurityAlert.Severity.WARNING, "x").subjectUser("ana").build();
        assertDoesNotThrow(() -> dispatcher.notify(alert));
    }

    @Test void historyIsPerUserAndStoresSafeErrors() {
        SecurityAlert alert = SecurityAlert.builder("QUARANTINE", SecurityAlert.Severity.WARNING, "x").connectionId(connectionId).build();
        long ok = history.pending(new TelegramAlertAdapter.Delivery("100", "ana", false, "e1"), alert);
        long failed = history.pending(new TelegramAlertAdapter.Delivery("999", null, true, "e1"), alert);
        assertEquals("PENDIENTE", jdbc.queryForObject("SELECT estado FROM sistema.notificaciones_historial WHERE id=?", String.class, ok));
        history.result(ok, true, null);
        history.result(failed, false, "Telegram respondió 403: Forbidden" + "x".repeat(400));

        var mine = history.list("ana", 50);
        assertEquals(1, mine.size(), "cada usuario ve solo su historial");
        assertEquals("ENVIADA", mine.get(0).get("estado"));
        assertEquals("ventas", mine.get(0).get("base"));
        var all = history.list(null, 50);
        assertEquals(2, all.size());
        String error = (String) all.stream().filter(r -> "FALLIDA".equals(r.get("estado"))).findFirst().orElseThrow().get("error");
        assertEquals(NotificationHistory.MAX_ERROR, error.length());
        assertTrue(history.alreadyNotified("e1"));
    }

    @Test void testNotificationRequiresALinkedChat() {
        assertThrows(IllegalStateException.class, () -> links.sendTest("eva"));
    }

    @Test void testNotificationIsSentToTheOwnChatAndRecorded() throws Exception {
        link("ana", "100");
        links.sendTest("ana");
        verify(adapter).sendDirect(eq("100"), contains("Notificación de prueba"));
        assertEquals("ENVIADA", history.list("ana", 5).get(0).get("estado"));

        doThrow(new TelegramClient.TelegramException("Telegram respondió 403: Forbidden", 403)).when(adapter).sendDirect(any(), any());
        assertThrows(TelegramClient.TelegramException.class, () -> links.sendTest("ana"));
        assertEquals("FALLIDA", history.list("ana", 5).get(0).get("estado"));
    }
}
