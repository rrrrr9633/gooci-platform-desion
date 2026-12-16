package com.gooci.console.web;

import com.gooci.console.common.ApiResult;
import com.gooci.console.service.CustomRequestService;
import com.gooci.console.service.ToolAccess;
import com.gooci.console.service.ToolReviews;
import com.gooci.console.web.dto.CustomRequestRowView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@RestController
@RequestMapping("/api/console/tools")
public class ToolController {
    private final ToolAccess access;
    private final ToolReviews reviews;
    private final CustomRequestService requests;
    public ToolController(ToolAccess access,ToolReviews reviews,CustomRequestService requests) {
        this.access=access; this.reviews=reviews; this.requests=requests;
    }
    @GetMapping
    public ApiResult<List<ToolAccess.Tool>> visible() { return ApiResult.ok(access.visible()); }
    @GetMapping("/{appCode}/open")
    public ApiResult<ToolAccess.Tool> open(@PathVariable String appCode) { return ApiResult.ok(access.require(appCode)); }
    @GetMapping("/manage")
    public ApiResult<ToolAccess.Management> manage() { return ApiResult.ok(access.management()); }
    @PostMapping("/batch")
    public ApiResult<Boolean> batch(@RequestBody ToolAccess.Batch command) {
        access.batch(command);
        return ApiResult.ok(true);
    }
    @PostMapping("/{projectId}/push")
    public ApiResult<Map<String,String>> push(@PathVariable String projectId) {
        return ApiResult.ok(Map.of("reviewId",reviews.push(projectId)));
    }
    @GetMapping("/mine")
    public ApiResult<List<ToolReviews.Review>> mine() { return ApiResult.ok(reviews.list(true)); }
    @GetMapping("/reviews")
    public ApiResult<List<ToolReviews.Review>> history() { return ApiResult.ok(reviews.list(false)); }
    @PostMapping("/reviews/{reviewId}")
    public ApiResult<Boolean> decide(@PathVariable String reviewId,@RequestBody ToolReviews.Verdict verdict) {
        reviews.decide(reviewId,verdict);
        return ApiResult.ok(true);
    }
    @GetMapping("/custom-requests")
    public ApiResult<List<CustomRequestRowView>> requests() {
        access.current(true,false);
        return ApiResult.ok(requests.listMine());
    }
}

@Configuration(proxyBeanMethods=false)
class ToolRoutes implements WebMvcConfigurer {
    private final ToolAccess access;
    ToolRoutes(ToolAccess access) { this.access=access; }
    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(HttpServletRequest request,HttpServletResponse response,Object handler) {
                access.current(true,false);
                return true;
            }
        }).addPathPatterns("/api/console/biz/apps/admin", "/api/console/biz/apps/hide",
                "/api/console/perm/**","/api/console/custom-requests");
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(HttpServletRequest request,HttpServletResponse response,Object handler) {
                Object vars=request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
                String code=vars instanceof Map<?,?> map && map.get("appCode") instanceof String value ? value : "AI_HUB";
                request.setAttribute("gooci.authorizedTool",access.require(code));
                response.setHeader("Cache-Control","no-store");
                return true;
            }
        }).addPathPatterns("/ext/**","/api/console/ai/hub","/api/console/ai/enter","/api/console/ai/packs/*/**");
    }
}
