package com.dbshield.infrastructure.service;
import com.dbshield.application.port.in.ThreatManageUseCase;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
/** Prueba de integración con PostgreSQL embebido: migraciones V1–V8 y flujo de claves de reportes. */
class PostgresReportTest {
  @Test void fullFlowOnRealPostgres() throws Exception {
    try (var pg = EmbeddedPostgres.start()) {
      var ds = pg.getPostgresDatabase();
      Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
      var jdbc = new JdbcTemplate(ds);
      jdbc.update("INSERT INTO users(username,password,role,is_active) VALUES ('ana','x','USER',true)");
      jdbc.update("INSERT INTO sistema.conexiones_bases_datos(propietario,nombre,host,puerto,motor,usuario_conexion,contrasena_cifrada,puerto_proxy) VALUES ('ana','defaultdb','aiven.io',25060,'POSTGRES','avn','x',15432)");
      jdbc.update("INSERT INTO sistema.conexiones_bases_datos(propietario,nombre,host,puerto,motor,usuario_conexion,contrasena_cifrada) VALUES ('admin','otra','h',5432,'POSTGRES','u','x')");
      jdbc.update("INSERT INTO audit_logs(timestamp,username,action,details,previous_hash,hash) VALUES (now(),'ana','LOGIN','secreto','0','h1')");
      var access = mock(DatabaseAccessService.class);
      var keys = new IntegrationKeyService(jdbc, access);
      var created = keys.createReportKey("ana", "PBI");
      String key = (String) created.get("key");
      assertTrue(key.startsWith("dbr_"));
      assertEquals("ana", keys.authenticateReports(key));
      assertEquals(1, keys.listReportKeys("ana").size());
      assertThrows(ResponseStatusException.class, () -> keys.authenticate(key, 1));
      // Constraint: una clave de reportes no puede atarse a una conexión ni escribir
      assertThrows(Exception.class, () -> jdbc.update("INSERT INTO sistema.claves_api(propietario,conexion_id,nombre,huella,prefijo,alcance) VALUES ('ana',1,'x','" + "a".repeat(64) + "','p','REPORTES')"));
      // Las claves de consulta existentes siguen funcionando
      var q = keys.create("ana", 1, "backend", false);
      assertEquals("ana", keys.authenticate((String) q.get("key"), 1).owner());
      keys.revoke("ana", ((Number) created.get("id")).longValue());
      assertThrows(ResponseStatusException.class, () -> keys.authenticateReports(key));
      var reports = new ReportService(jdbc, new ObjectMapper(), access, mock(ThreatManageUseCase.class));
      var conns = reports.conexiones("ana");
      assertEquals(1, conns.size()); assertEquals(true, conns.get(0).get("protegida_por_proxy"));
      var act = reports.actividad("ana");
      assertEquals(1, act.size()); assertEquals("LOGIN", act.get(0).get("accion")); assertFalse(act.get(0).containsKey("details"));
      System.out.println("POSTGRES_OK " + conns + " " + act);
    }
  }
}
