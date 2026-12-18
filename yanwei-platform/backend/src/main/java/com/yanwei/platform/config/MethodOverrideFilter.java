package com.yanwei.platform.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import java.util.Set;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 云上外层 nginx 常只放行 GET/POST，PUT 直接 403。
 * 人用页把写操作改成 POST，用头带回原来的方法。
 */
public class MethodOverrideFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-HTTP-Method-Override";
    private static final Set<String> ALLOWED = Set.of("PUT", "PATCH", "DELETE");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if ("POST".equalsIgnoreCase(request.getMethod())) {
            String override = request.getHeader(HEADER);
            if (override != null && !override.isBlank()) {
                String method = override.trim().toUpperCase(Locale.ROOT);
                if (ALLOWED.contains(method)) {
                    chain.doFilter(new HttpServletRequestWrapper(request) {
                        @Override
                        public String getMethod() {
                            return method;
                        }
                    }, response);
                    return;
                }
            }
        }
        chain.doFilter(request, response);
    }
}
