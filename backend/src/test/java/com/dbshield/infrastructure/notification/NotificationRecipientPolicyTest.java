package com.dbshield.infrastructure.notification;

import com.dbshield.domain.model.SecurityAlert;
import com.dbshield.domain.model.SecurityAlert.Severity;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Reglas de destinatarios: quién recibe cada alerta y sin duplicados. */
class NotificationRecipientPolicyTest {

    static final class FakeDirectory implements NotificationRecipientPolicy.Directory {
        final Set<String> users = new HashSet<>();
        final Map<Long, List<String>> responsibles = new HashMap<>();
        final Map<String, NotificationRecipientPolicy.Link> links = new HashMap<>();
        String admin = "999";

        FakeDirectory user(String name, String chat) {
            users.add(name);
            if (chat != null) links.put(name, new NotificationRecipientPolicy.Link(name, chat, true, true));
            return this;
        }
        @Override public boolean isKnownUser(String u) { return users.contains(u); }
        @Override public List<String> responsiblesOf(long id) { return responsibles.getOrDefault(id, List.of()); }
        @Override public Optional<NotificationRecipientPolicy.Link> linkOf(String u) { return Optional.ofNullable(links.get(u)); }
        @Override public String adminChatId() { return admin; }
    }

    static SecurityAlert alert(String type, Severity severity, String subject, Long connection) {
        return SecurityAlert.builder(type, severity, "t").subjectUser(subject).connectionId(connection).build();
    }

    static List<String> chats(List<NotificationRecipientPolicy.Target> targets) {
        return targets.stream().map(NotificationRecipientPolicy.Target::chatId).toList();
    }

    @Test void personalEventGoesToAffectedUser() {
        var dir = new FakeDirectory().user("ana", "100");
        var targets = NotificationRecipientPolicy.resolve(alert("SESSION_SUSPICIOUS", Severity.WARNING, "ana", null), dir);
        assertEquals(List.of("100"), chats(targets));
        assertEquals("ana", targets.get(0).username());
    }

    @Test void failedLoginsReachIdentifiedUserAndKeepAdminAlert() {
        var dir = new FakeDirectory().user("ana", "100");
        var targets = NotificationRecipientPolicy.resolve(alert("LOGIN_BRUTE_FORCE", Severity.WARNING, "ana", null), dir);
        assertEquals(List.of("999", "100"), chats(targets));
        assertTrue(targets.get(0).admin());
    }

    @Test void unknownAccountEscalatesOnlyToAdmin() {
        var dir = new FakeDirectory().user("ana", "100");
        // "Ana" no coincide exactamente: no se confunde con la cuenta "ana".
        assertEquals(List.of("999"), chats(NotificationRecipientPolicy.resolve(alert("SESSION_SUSPICIOUS", Severity.WARNING, "Ana", null), dir)));
        assertEquals(List.of("999"), chats(NotificationRecipientPolicy.resolve(alert("SESSION_SUSPICIOUS", Severity.WARNING, null, null), dir)));
    }

    @Test void databaseIncidentReachesAllLinkedResponsibles() {
        var dir = new FakeDirectory().user("ana", "100").user("luis", "200").user("sin_tg", null);
        dir.responsibles.put(7L, List.of("ana", "luis", "sin_tg"));
        var targets = NotificationRecipientPolicy.resolve(alert("QUARANTINE", Severity.WARNING, null, 7L), dir);
        assertEquals(List.of("100", "200"), chats(targets), "no crítico: sin administrador");
    }

    @Test void criticalIncidentReachesAdminAndResponsibles() {
        var dir = new FakeDirectory().user("ana", "100");
        dir.responsibles.put(7L, List.of("ana"));
        assertEquals(List.of("999", "100"), chats(NotificationRecipientPolicy.resolve(alert("PROXY_BLOCKED", Severity.CRITICAL, null, 7L), dir)));
    }

    @Test void noDuplicateRecipients() {
        var dir = new FakeDirectory().user("ana", "100").user("admin", "999");
        dir.responsibles.put(7L, List.of("ana", "ana", "admin"));
        var targets = NotificationRecipientPolicy.resolve(alert("PROXY_BLOCKED", Severity.CRITICAL, null, 7L), dir);
        assertEquals(List.of("999", "100"), chats(targets), "el admin que también es responsable recibe una sola copia");
    }

    @Test void systemErrorGoesToAdmin() {
        assertEquals(List.of("999"), chats(NotificationRecipientPolicy.resolve(alert("SYSTEM_ERROR", Severity.WARNING, null, null), new FakeDirectory())));
    }

    @Test void databaseWithoutResponsiblesEscalatesToAdmin() {
        assertEquals(List.of("999"), chats(NotificationRecipientPolicy.resolve(alert("QUARANTINE", Severity.WARNING, null, 42L), new FakeDirectory())));
    }

    @Test void preferencesAreRespected() {
        var dir = new FakeDirectory().user("ana", null);
        dir.links.put("ana", new NotificationRecipientPolicy.Link("ana", "100", false, true));
        dir.responsibles.put(7L, List.of("ana"));
        assertEquals(List.of(), chats(NotificationRecipientPolicy.resolve(alert("SESSION_SUSPICIOUS", Severity.WARNING, "ana", null), dir)));
        assertEquals(List.of("100"), chats(NotificationRecipientPolicy.resolve(alert("QUARANTINE", Severity.WARNING, null, 7L), dir)));
    }
}
