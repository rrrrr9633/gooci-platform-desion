package io.dsh.runtime.api.http;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Bound JSON before deserialization, including requests without Content-Length. */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class JsonBodyLimitFilter extends OncePerRequestFilter {
    private static final int MAXIMUM = 128 * 1024;
    /** Revision uploads carry the app's function sources; their content limits are enforced by the runtime. */
    private static final int REVISION_MAXIMUM = io.dsh.runtime.control.AppRevisionService.MAXIMUM_BODY;
    private static final java.util.regex.Pattern REVISIONS = java.util.regex.Pattern.compile("/v1/tenants/[^/]+/apps/[^/]+/envs/dev/revisions");
    /** Complete entity sets of large applications. */
    private static final int SCHEMA_MAXIMUM = 1024 * 1024;
    private static final java.util.regex.Pattern SCHEMA_PLANS = java.util.regex.Pattern.compile("/v1/tenants/[^/]+/apps/[^/]+/envs/[a-z]+/schema:plan");
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String type = request.getContentType();
        if (type == null || !(type.toLowerCase(java.util.Locale.ROOT).startsWith("application/json")
                || type.toLowerCase(java.util.Locale.ROOT).contains("+json"))) {
            chain.doFilter(request, response); return;
        }
        boolean post = "POST".equals(request.getMethod());
        int maximum = post && REVISIONS.matcher(request.getRequestURI()).matches() ? REVISION_MAXIMUM
                : post && SCHEMA_PLANS.matcher(request.getRequestURI()).matches() ? SCHEMA_MAXIMUM : MAXIMUM;
        if (request.getContentLengthLong() > maximum) { tooLarge(response, maximum); return; }
        byte[] bytes = request.getInputStream().readNBytes(maximum + 1);
        if (bytes.length > maximum) { tooLarge(response, maximum); return; }
        var stream = new ByteArrayInputStream(bytes);
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override public int getContentLength() { return bytes.length; }
            @Override public long getContentLengthLong() { return bytes.length; }
            @Override public ServletInputStream getInputStream() {
                return new ServletInputStream() {
                    @Override public int read() { return stream.read(); }
                    @Override public int read(byte[] target, int offset, int length) { return stream.read(target, offset, length); }
                    @Override public boolean isFinished() { return stream.available() == 0; }
                    @Override public boolean isReady() { return true; }
                    @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException("Synchronous API only"); }
                };
            }
            @Override public BufferedReader getReader() { return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8)); }
        }, response);
    }
    private static void tooLarge(HttpServletResponse response, int maximum) throws IOException {
        response.setStatus(413); response.setContentType("application/json");
        response.getWriter().write("{\"code\":\"RESOURCE_LIMIT\",\"message\":\"JSON request exceeds " + (maximum / 1024) + " KiB\"}");
    }
}
