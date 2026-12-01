package com.dbshield.infrastructure.adapter.out.persistence;
import com.dbshield.infrastructure.adapter.out.persistence.entity.ProxyHistoryEvent;
import org.springframework.data.jpa.repository.*;
import java.time.Instant;
import java.util.List;
public interface ProxyHistoryRepository extends JpaRepository<ProxyHistoryEvent,String>, JpaSpecificationExecutor<ProxyHistoryEvent> {
    long countByDecisionAndTimestampAfter(String decision, Instant after);
    long countByDecision(String decision);
    long countByConnectionIdAndDecisionAndTimestampAfter(Long connectionId, String decision, Instant after);
    /** Detecciones (regla con la consulta ejecutada): modo detección, lectura masiva, logs del proveedor. */
    @Query("select count(e) from ProxyHistoryEvent e where e.connectionId = ?1 and e.decision = 'allowed' and e.rule <> '' and e.timestamp > ?2")
    long countDetected(Long connectionId, Instant after);
    ProxyHistoryEvent findFirstByConnectionIdAndRuleNotOrderByTimestampDesc(Long connectionId, String rule);

    /** Total de decisiones por regla (solo bloqueos). */
    @Query("select e.rule as ruleName, count(e) as total from ProxyHistoryEvent e where e.decision = 'blocked' group by e.rule")
    List<CountRow> countBlockedByRule();

    /** Decisiones agrupadas por conexión registrada y resultado. */
    @Query("select e.connectionId as connectionId, e.decision as decision, count(e) as total from ProxyHistoryEvent e group by e.connectionId, e.decision")
    List<ConnectionCountRow> countByConnectionAndDecision();

    /** Eventos de la ruta predeterminada (sin conexión registrada), agrupados por base y usuario. */
    @Query("select e.databaseName as databaseName, e.databaseUser as databaseUser, e.decision as decision, count(e) as total from ProxyHistoryEvent e where e.connectionId is null group by e.databaseName, e.databaseUser, e.decision")
    List<DefaultRouteCountRow> countDefaultRouteByDatabase();

    interface DefaultRouteCountRow { String getDatabaseName(); String getDatabaseUser(); String getDecision(); long getTotal(); }
    interface CountRow { String getRuleName(); long getTotal(); }
    interface ConnectionCountRow { Long getConnectionId(); String getDecision(); long getTotal(); }
}
