package com.dbshield.sdk.spring;

import com.dbshield.sdk.BlockListener;
import com.dbshield.sdk.DbShieldDataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.boot.autoconfigure.security.SecurityProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Se activa sola al agregar el SDK a una aplicación Spring Boot:
 * <ul>
 *   <li>envuelve cada {@link DataSource} con {@link DbShieldDataSource};</li>
 *   <li>registra {@link DbShieldContextFilter} justo después de Spring Security;</li>
 *   <li>deja que Flyway migre con el DataSource original: las migraciones crean tablas,
 *       y eso es justo lo que DB-Shield no permite a la aplicación.</li>
 * </ul>
 * Para reaccionar a los bloqueos, declarar un bean {@link BlockListener}.
 */
@AutoConfiguration
@ConditionalOnClass(DataSource.class)
@ConditionalOnProperty(prefix = "dbshield.sdk", name = "enabled", havingValue = "true", matchIfMissing = true)
public class DbShieldAutoConfiguration {

    @Bean
    static BeanPostProcessor dbShieldDataSourceWrapper(Environment environment, ObjectProvider<BlockListener> listeners) {
        return new BeanPostProcessor() {
            private DbShieldProperties properties;

            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (!(bean instanceof DataSource dataSource) || bean instanceof DbShieldDataSource) {
                    return bean;
                }
                if (properties == null) {
                    properties = Binder.get(environment).bind("dbshield.sdk", DbShieldProperties.class)
                            .orElseGet(DbShieldProperties::new);
                }
                if (properties.getExcludeBeans().contains(beanName)) {
                    return bean;
                }
                return DbShieldDataSource.wrap(dataSource)
                        .mode(properties.getMode())
                        .engine(properties.getEngine())
                        .addContext(properties.isAddContext())
                        .requireNative(properties.isRequireNative())
                        .listener(listeners.getIfAvailable(() -> BlockListener.LOG))
                        .build();
            }
        };
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.flywaydb.core.Flyway")
    static class FlywayConfiguration {
        @Bean
        FlywayConfigurationCustomizer dbShieldFlywayUsesTargetDataSource() {
            return configuration -> {
                if (configuration.getDataSource() instanceof DbShieldDataSource shielded) {
                    configuration.dataSource(shielded.getTarget());
                }
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "org.springframework.web.filter.OncePerRequestFilter")
    @ConditionalOnProperty(prefix = "dbshield.sdk.filter", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class ContextFilterConfiguration {
        @Bean
        FilterRegistrationBean<DbShieldContextFilter> dbShieldContextFilter() {
            FilterRegistrationBean<DbShieldContextFilter> registration =
                    new FilterRegistrationBean<>(new DbShieldContextFilter());
            registration.setName("dbShieldContextFilter");
            // Después de Spring Security, para que el usuario ya esté autenticado.
            registration.setOrder(SecurityProperties.DEFAULT_FILTER_ORDER + 1);
            return registration;
        }
    }
}
