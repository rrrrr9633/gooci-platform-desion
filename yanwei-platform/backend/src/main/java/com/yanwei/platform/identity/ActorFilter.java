package com.yanwei.platform.identity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yanwei.platform.common.ApiResult;
import com.yanwei.platform.service.ActorService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * @ClassName ActorFilter
 * @Description 每个接口带上谷器跳转票，换成当前操作人
 */
public class ActorFilter extends OncePerRequestFilter {

    private final ActorService actors;
    private final ObjectMapper mapper;

    public ActorFilter(ActorService actors, ObjectMapper mapper) {
        this.actors = actors;
        this.mapper = mapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            actors.bindRequest(request.getHeader("X-Yanwei-Handoff"));
            chain.doFilter(request, response);
        } catch (IllegalArgumentException ex) {
            response.setStatus(401);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            mapper.writeValue(response.getWriter(), ApiResult.fail(ex.getMessage()));
        } finally {
            CurrentActor.clear();
        }
    }
}
