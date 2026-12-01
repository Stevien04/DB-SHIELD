package com.dbshield.sdk.spring;

import static org.junit.jupiter.api.Assertions.*;

import com.dbshield.sdk.AppContext;
import com.dbshield.sdk.BlockListener;
import com.dbshield.sdk.DbShieldContext;
import com.dbshield.sdk.DbShieldDataSource;
import com.dbshield.sdk.Mode;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class DbShieldAutoConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(DbShieldAutoConfiguration.class))
            .withBean("dataSource", DataSource.class, () -> {
                JdbcDataSource h2 = new JdbcDataSource();
                h2.setURL("jdbc:h2:mem:spring" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
                return h2;
            });

    @Test
    void wrapsDataSources() {
        runner.withPropertyValues("dbshield.sdk.mode=DETECT", "dbshield.sdk.engine=POSTGRESQL").run(context -> {
            DataSource ds = context.getBean(DataSource.class);
            assertInstanceOf(DbShieldDataSource.class, ds);
            assertEquals(Mode.DETECT, ((DbShieldDataSource) ds).getMode());
            assertInstanceOf(JdbcDataSource.class, ds.unwrap(JdbcDataSource.class));
            assertFalse(context.containsBean("dbShieldContextFilter"), "sin web no hay filtro");
        });
    }

    @Test
    void flywayMigratesWithTheOriginalDataSource() {
        runner.withConfiguration(AutoConfigurations.of(org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration.class))
                .withPropertyValues("dbshield.sdk.engine=POSTGRESQL", "spring.flyway.locations=classpath:dbshield-test-migration")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertTrue(context.containsBean("flyway"), () -> String.join(",", context.getBeanDefinitionNames()));
                    var ds = context.getBean(DataSource.class);
                    assertInstanceOf(DbShieldDataSource.class, ds);
                    try (var c = ds.getConnection(); var s = c.createStatement(); var rs = s.executeQuery("SELECT COUNT(*) FROM clientes WHERE id > 0")) {
                        rs.next();
                        assertEquals(1, rs.getInt(1));
                        assertThrows(java.sql.SQLException.class, () -> s.execute("CREATE TABLE otra (id INT)"));
                    }
                });
    }

    @Test
    void canBeDisabledOrExcluded() {
        runner.withPropertyValues("dbshield.sdk.enabled=false")
                .run(context -> assertInstanceOf(JdbcDataSource.class, context.getBean(DataSource.class)));
        runner.withPropertyValues("dbshield.sdk.exclude-beans=dataSource")
                .run(context -> assertInstanceOf(JdbcDataSource.class, context.getBean(DataSource.class)));
    }

    @Test
    void usesTheApplicationsListener() {
        AtomicReference<String> rule = new AtomicReference<>();
        runner.withPropertyValues("dbshield.sdk.engine=POSTGRESQL")
                .withBean(BlockListener.class, () -> q -> rule.set(q.rule()))
                .run(context -> {
                    var ds = context.getBean(DataSource.class);
                    try (var c = ds.getConnection(); var s = c.createStatement()) {
                        assertThrows(java.sql.SQLException.class, () -> s.execute("SELECT 1 UNION SELECT 2"));
                    }
                    assertEquals("UNION_NO_PERMITIDO", rule.get());
                });
    }

    @Test
    void webFilterFillsTheContext() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DbShieldAutoConfiguration.class))
                .run(context -> {
                    @SuppressWarnings("unchecked")
                    FilterRegistrationBean<DbShieldContextFilter> registration =
                            context.getBean("dbShieldContextFilter", FilterRegistrationBean.class);
                    assertEquals(-99, registration.getOrder());
                    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/clientes/buscar");
                    request.setQueryString("q=secreto");
                    request.setRemoteAddr("190.45.10.20");
                    request.setUserPrincipal(() -> "maria@empresa.com");
                    AtomicReference<AppContext> seen = new AtomicReference<>();
                    registration.getFilter().doFilter(request, new MockHttpServletResponse(),
                            new MockFilterChain(new jakarta.servlet.http.HttpServlet() {
                                @Override
                                protected void service(jakarta.servlet.http.HttpServletRequest req,
                                                       jakarta.servlet.http.HttpServletResponse res) {
                                    seen.set(DbShieldContext.current());
                                }
                            }));
                    assertEquals(new AppContext("maria@empresa.com", "190.45.10.20", "/clientes/buscar"), seen.get());
                    assertNull(DbShieldContext.current(), "el contexto se limpia al terminar la petición");
                });
    }
}
