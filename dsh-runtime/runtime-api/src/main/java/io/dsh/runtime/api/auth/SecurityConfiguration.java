package io.dsh.runtime.api.auth;

import io.dsh.runtime.contract.PlatformException;
import io.dsh.runtime.contract.ErrorCode;
import org.springframework.dao.DataAccessException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
public class SecurityConfiguration {
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, TokenService tokens) throws Exception {
        http.csrf(csrf -> csrf.disable()).cors(cors -> cors.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable()).formLogin(login -> login.disable()).httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .authorizeHttpRequests(auth -> auth.requestMatchers(HttpMethod.POST, "/oauth/token").permitAll().anyRequest().authenticated())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, error) -> unauthorized(response))
                        .accessDeniedHandler((request, response, error) -> {
                            response.setStatus(403); response.setContentType("application/json");
                            response.getWriter().write("{\"code\":\"FORBIDDEN\",\"message\":\"Access denied\"}");
                        }))
                .addFilterBefore(new BearerFilter(tokens), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
    static void unauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(401); response.setContentType("application/json");
        response.setHeader("WWW-Authenticate", "Bearer");
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write("{\"code\":\"UNAUTHENTICATED\",\"message\":\"Authentication required\"}");
    }
    static void unavailable(HttpServletResponse response) throws IOException {
        response.setStatus(503); response.setContentType("application/json");
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write("{\"code\":\"SERVICE_UNAVAILABLE\",\"message\":\"Service temporarily unavailable\"}");
    }
    private static final class BearerFilter extends OncePerRequestFilter {
        private final TokenService tokens;
        private BearerFilter(TokenService tokens) { this.tokens = tokens; }
        @Override protected boolean shouldNotFilter(HttpServletRequest request) {
            return "POST".equals(request.getMethod()) && "/oauth/token".equals(request.getServletPath());
        }
        @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            String header = request.getHeader("Authorization");
            if (header != null) {
                if (!header.startsWith("Bearer ") || header.length() > 16400) { unauthorized(response); return; }
                try {
                    var actor = tokens.authenticate(header.substring(7));
                    var authentication = UsernamePasswordAuthenticationToken.authenticated(actor, null, List.of());
                    var context = SecurityContextHolder.createEmptyContext();
                    context.setAuthentication(authentication); SecurityContextHolder.setContext(context);
                } catch (PlatformException e) {
                    if (e.code() == ErrorCode.UNAUTHENTICATED) unauthorized(response);
                    else unavailable(response);
                    return;
                } catch (DataAccessException e) { unavailable(response); return; }
            }
            chain.doFilter(request, response);
        }
    }
}
