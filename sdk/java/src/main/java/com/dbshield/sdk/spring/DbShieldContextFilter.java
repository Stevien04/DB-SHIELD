package com.dbshield.sdk.spring;

import com.dbshield.sdk.DbShieldContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.Principal;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Toma de cada petición el usuario autenticado ({@code getUserPrincipal()}, que Spring
 * Security llena), la IP del visitante ({@code getRemoteAddr()}) y la ruta sin query
 * string, y los deja en {@link DbShieldContext} mientras dura la petición.
 *
 * <p>Detrás de un balanceador, la IP real llega solo si la aplicación confía en sus
 * cabeceras ({@code server.forward-headers-strategy=native} o {@code framework}). El
 * filtro no lee {@code X-Forwarded-For} por su cuenta: cualquiera podría falsificarla.
 */
public class DbShieldContextFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Principal principal = request.getUserPrincipal();
        try (DbShieldContext.Scope ignored = DbShieldContext.open(
                principal == null ? null : principal.getName(), request.getRemoteAddr(), request.getRequestURI())) {
            chain.doFilter(request, response);
        }
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }
}
