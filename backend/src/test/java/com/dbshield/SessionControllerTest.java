package com.dbshield;

import com.dbshield.infrastructure.adapter.in.web.controller.SessionController;
import com.dbshield.infrastructure.security.JwtService;
import com.dbshield.infrastructure.security.SessionRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SessionControllerTest {
    @Test void listsAndRevokesOnlyAuthenticatedPrincipal() {
        SessionRegistry registry = mock(SessionRegistry.class);
        JwtService jwt = mock(JwtService.class);
        Authentication identity = mock(Authentication.class);
        when(identity.getName()).thenReturn("ana");
        when(jwt.sessionId("jwt")).thenReturn("abc-id");
        when(registry.list("ana")).thenReturn(List.of(new SessionRegistry.SessionView("abc-id", 1, 2)));
        SessionController controller = new SessionController(registry, jwt, mock(com.dbshield.application.port.out.AuditPort.class),
                mock(com.dbshield.infrastructure.adapter.out.persistence.AuditLogRepository.class));
        assertEquals(1, controller.list(identity).size());
        assertEquals(204, controller.logout(identity, "Bearer jwt").getStatusCode().value());
        verify(registry).revoke("ana", "abc-id");
        controller.revoke(identity, "some-other-session");
        verify(registry).revoke("ana", "some-other-session");
        controller.logoutAll(identity);
        verify(registry).revokeAll("ana");
    }
}
