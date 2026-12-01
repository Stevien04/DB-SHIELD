package com.dbshield.infrastructure.security;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {
    private final UserDetailsServiceImpl userDetailsService;
    private final JwtRequestFilter jwtRequestFilter;
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .csrf(AbstractHttpConfigurer::disable)
            .cors(org.springframework.security.config.Customizer.withDefaults())
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/v1/auth/fix").denyAll()
                .requestMatchers("/actuator/health", "/actuator/prometheus").permitAll()
                .requestMatchers(org.springframework.http.HttpMethod.POST,
                        "/api/v1/auth/login", "/api/v1/auth/register", "/api/v1/auth/google").permitAll()
                .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/auth/google/config").permitAll()
                .requestMatchers("/api/v1/auth/**").authenticated()
                .requestMatchers(org.springframework.http.HttpMethod.POST,"/api/v1/integration/query").permitAll()
                // Lotes de logs del proveedor: se autentican con una clave de logs (X-API-Key).
                .requestMatchers(org.springframework.http.HttpMethod.POST,"/api/v1/provider-logs/ingest/*").permitAll()
                // Enlace de los agentes en la nube del cliente: se autentican con X-Agent-Key.
                .requestMatchers("/api/v1/agents/uplink/**").permitAll()
                // El stream SSE se autentica con un ticket de un solo uso (ver AlertStreamController).
                .requestMatchers(org.springframework.http.HttpMethod.GET,"/api/v1/alerts/stream").permitAll()
                .requestMatchers(org.springframework.http.HttpMethod.GET,"/api/v1/reports/**").permitAll() // Autenticado por clave de reportes (X-API-Key)
                .requestMatchers("/api/v1/users/**", "/api/v1/audit-log/**").hasRole("ADMIN_DBA")
                .anyRequest().authenticated()
            )
            .sessionManagement(sess -> sess.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authenticationProvider(authenticationProvider())
            .addFilterBefore(jwtRequestFilter, UsernamePasswordAuthenticationFilter.class)
            .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, error) -> response.sendError(401)));
        return http.build();
    }
    @Bean
    public AuthenticationProvider authenticationProvider() {
        DaoAuthenticationProvider authProvider = new DaoAuthenticationProvider();
        authProvider.setUserDetailsService(userDetailsService);
        authProvider.setPasswordEncoder(passwordEncoder());
        return authProvider;
    }
    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}

