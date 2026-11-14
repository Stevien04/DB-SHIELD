package com.dbshield.infrastructure.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Log de acceso HTTP con identificador de correlación.
 * - Acepta X-Request-Id del cliente (si es seguro) o genera uno, y lo devuelve en la respuesta.
 * - Lo coloca en el MDC (requestId, user) para que todas las líneas de log de la petición lo incluyan.
 * - Registra método, ruta, estado y duración. Nunca registra cuerpo, query string ni cabeceras
 *   (pueden contener contraseñas o tokens).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestLoggingFilter extends OncePerRequestFilter {
    public static final String HEADER = "X-Request-Id";
    public static final String USER_ATTRIBUTE = "dbshield.authenticatedUser";
    private static final Logger ACCESS = LoggerFactory.getLogger("dbshield.access");
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._-]{8,64}");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String incoming = request.getHeader(HEADER);
        String requestId = incoming != null && SAFE_ID.matcher(incoming).matches()
                ? incoming : UUID.randomUUID().toString();
        long start = System.nanoTime();
        MDC.put("requestId", requestId);
        response.setHeader(HEADER, requestId);
        try {
            chain.doFilter(request, response);
        } finally {
            Object user = request.getAttribute(USER_ATTRIBUTE);
            if (user != null) MDC.put("user", user.toString());
            long millis = (System.nanoTime() - start) / 1_000_000;
            int status = response.getStatus();
            String path = request.getRequestURI();
            if (path.startsWith("/actuator")) {
                ACCESS.debug("{} {} -> {} ({} ms)", request.getMethod(), path, status, millis);
            } else if (status >= 500) {
                ACCESS.error("{} {} -> {} ({} ms)", request.getMethod(), path, status, millis);
            } else if (status >= 400) {
                ACCESS.warn("{} {} -> {} ({} ms)", request.getMethod(), path, status, millis);
            } else {
                ACCESS.info("{} {} -> {} ({} ms)", request.getMethod(), path, status, millis);
            }
            MDC.remove("requestId");
            MDC.remove("user");
        }
    }
}
