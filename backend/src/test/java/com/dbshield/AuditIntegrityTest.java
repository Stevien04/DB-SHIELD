package com.dbshield;
import com.dbshield.infrastructure.adapter.out.audit.*;
import com.dbshield.infrastructure.adapter.out.persistence.*;
import com.dbshield.infrastructure.adapter.out.persistence.entity.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DataJpaTest(showSql=false) @ActiveProfiles("test")
@Import({ImmutableAuditAdapter.class,AuditIntegrityService.class,ObjectMapper.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
class AuditIntegrityTest {
    @Autowired AuditLogRepository audits;
    @Autowired AuditChainHeadRepository heads;
    @Autowired ImmutableAuditAdapter writer;
    @Autowired AuditIntegrityService verifier;
    @BeforeEach void reset() {
        audits.deleteAll(); heads.deleteAll();
        var head=new AuditChainHead(); head.setId(1); head.setLastId(0); head.setLastHash(AuditHashes.GENESIS);
        heads.saveAndFlush(head);
    }
    @Test void concurrentWritersProduceOneVerifiableChain() throws Exception {
        try(var pool=Executors.newFixedThreadPool(4)) {
            var tasks=new java.util.ArrayList<Future<?>>();
            for(int i=0;i<16;i++) tasks.add(pool.submit(()->writer.logAdminAction("test","TEST","quoted \"data\"\nline")));
            for(var task:tasks) task.get(15,TimeUnit.SECONDS);
        }
        assertEquals(16,audits.count());
        assertEquals(true,verifier.verify().get("fullyVerified"));
    }
    @Test void detectsChangedContentAndRemovedTail() {
        writer.logAdminAction("test","FIRST","one");
        var row=audits.findTopByOrderByIdDesc().orElseThrow();
        row.setDetails("altered"); audits.saveAndFlush(row);
        assertEquals(false,verifier.verify().get("valid"));
        reset();
        writer.logAdminAction("test","SECOND","two");
        audits.deleteAll();
        assertEquals(false,verifier.verify().get("valid"));
        assertThrows(AuditUnavailableException.class,()->writer.logAdminAction("test","THIRD","three"));
    }
    @Test void persistenceFailureIsNotSwallowed() {
        var repository=mock(AuditLogRepository.class);
        var headRepo=mock(AuditChainHeadRepository.class);
        when(headRepo.lockHead()).thenThrow(new IllegalStateException("db unavailable"));
        assertThrows(AuditUnavailableException.class,()->new ImmutableAuditAdapter(repository,headRepo,new ObjectMapper()).logAdminAction("x","ACTION","details"));
        verifyNoInteractions(repository);
    }
}
