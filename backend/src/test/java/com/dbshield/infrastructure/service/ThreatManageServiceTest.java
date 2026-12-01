package com.dbshield.infrastructure.service;

import com.dbshield.application.port.out.AuditPort;
import com.dbshield.application.port.out.ClientDatabasePort;
import com.dbshield.application.port.out.ClientDatabaseRepositoryPort;
import com.dbshield.domain.model.ClientDatabase;
import com.dbshield.domain.model.DbType;
import com.dbshield.infrastructure.adapter.out.persistence.UserRepository;
import com.dbshield.infrastructure.adapter.out.persistence.entity.UserEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Restaurar/depurar: "q:<id>" va a la cuarentena de la extensión; otra clave, a la columna-bandera. */
class ThreatManageServiceTest {
    ClientDatabaseRepositoryPort repository = mock(ClientDatabaseRepositoryPort.class);
    ClientDatabasePort databases = mock(ClientDatabasePort.class);
    AuditPort audit = mock(AuditPort.class);
    UserRepository users = mock(UserRepository.class);
    ThreatManageService service = new ThreatManageService(repository, databases, audit, users);
    ClientDatabase db = ClientDatabase.builder().id(5L).name("ventas").dbType(DbType.POSTGRES)
            .quarantineTable("clientes").quarantinePkColumn("id").quarantineFlagColumn("en_cuarentena").build();

    @BeforeEach void setUp() {
        UserEntity admin = new UserEntity(); admin.setUsername("dba"); admin.setRole("ADMIN_DBA");
        UserEntity user = new UserEntity(); user.setUsername("ana"); user.setRole("USER");
        when(users.findByUsername("dba")).thenReturn(Optional.of(admin));
        when(users.findByUsername("ana")).thenReturn(Optional.of(user));
        when(repository.findById(5L)).thenReturn(Optional.of(db));
    }

    @Test void extensionRowsUseQuarantineFunctions() {
        service.restoreThreat("dba", 5L, "q:7");
        service.purgeThreat("dba", 5L, "q:8");
        verify(databases).restoreExtensionQuarantine(db, 7L);
        verify(databases).purgeExtensionQuarantine(db, 8L);
        verify(databases, never()).restoreRecord(any(), any(), any(), any(), any());
        verify(databases, never()).deleteRecord(any(), any(), any(), any());
        verify(audit).logAdminAction(eq("dba"), eq("RESTORE_THREAT_PRE"), contains("q:7"));
    }

    @Test void flaggedRowsKeepOriginalBehaviour() {
        service.restoreThreat("dba", 5L, "15");
        service.purgeThreat("dba", 5L, "16");
        verify(databases).restoreRecord(db, "clientes", "id", "en_cuarentena", "15");
        verify(databases).deleteRecord(db, "clientes", "id", "16");
        verify(databases, never()).restoreExtensionQuarantine(any(), anyLong());
    }

    @Test void malformedExtensionIdIsNotTreatedAsExtension() {
        service.restoreThreat("dba", 5L, "q:7; DROP");
        verify(databases, never()).restoreExtensionQuarantine(any(), anyLong());
    }

    @Test void onlyDbaCanRestoreOrPurge() {
        assertThrows(SecurityException.class, () -> service.restoreThreat("ana", 5L, "q:7"));
        assertThrows(SecurityException.class, () -> service.purgeThreat("ana", 5L, "q:7"));
        verifyNoInteractions(databases);
    }
}
