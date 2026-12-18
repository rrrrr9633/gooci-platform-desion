package com.gooci.console.web;

import com.gooci.console.common.ApiResult;
import com.gooci.console.common.BusinessException;
import com.gooci.console.security.LoginUserHolder;
import com.gooci.console.service.AiModelService;
import com.gooci.console.service.AiProviderVault;
import com.gooci.console.service.OpsService;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/ops")
public class OpsModelController {
    private final OpsService ops;
    private final JdbcTemplate db;
    private final AiModelService models;
    private final AiProviderVault providers;

    public OpsModelController(OpsService ops, JdbcTemplate db, AiModelService models, AiProviderVault providers) {
        this.ops = ops;
        this.db = db;
        this.models = models;
        this.providers = providers;
    }

    private void requireOps() {
        if (!LoginUserHolder.ops()) throw new BusinessException("请使用运营账号登录");
        ops.session();
    }

    private void enterprise(String id, boolean lock) {
        requireOps();
        String sql = "SELECT id FROM gooci_console.tm_enter WHERE id=? AND is_delete='0'";
        if (db.queryForList(sql + (lock ? " FOR UPDATE" : ""), String.class, id).isEmpty())
            throw new BusinessException("企业不存在或已注销");
    }

    @GetMapping("/enters/{enterId}/ai/models")
    public ApiResult<AiModelService.Editor> read(@PathVariable String enterId) {
        enterprise(enterId, false);
        return ApiResult.ok(models.editor(enterId));
    }

    @PostMapping("/enters/{enterId}/ai/models")
    @Transactional
    public ApiResult<AiModelService.Editor> save(@PathVariable String enterId, @RequestBody AiModelService.Grant grant) {
        enterprise(enterId, true);
        return ApiResult.ok(models.save(enterId, grant));
    }

    @GetMapping("/enters/{enterId}/ai/providers")
    public ApiResult<List<AiProviderVault.Status>> providers(@PathVariable String enterId) {
        enterprise(enterId, false);
        return ApiResult.ok(providers.statuses(enterId));
    }

    @PostMapping("/enters/{enterId}/ai/providers/{provider}")
    @Transactional
    public ApiResult<List<AiProviderVault.Status>> update(@PathVariable String enterId, @PathVariable String provider,
                                                         @RequestBody ObjectNode body) {
        enterprise(enterId, true);
        if (!body.path("enabled").isBoolean() || !body.path("clear").isBoolean()
                || (body.has("key") && !body.path("key").isTextual()))
            throw new BusinessException("请检查供应商设置");
        return ApiResult.ok(providers.update(enterId, provider, body.path("enabled").booleanValue(),
                body.path("clear").booleanValue(), body.path("key").textValue()));
    }

    // Never reflect JSON parsing or JDBC exception details back to the operator.
    @ExceptionHandler(Exception.class)
    public ApiResult<Void> failure(Exception e) {
        return ApiResult.fail(e instanceof BusinessException ? e.getMessage() : "模型配置失败，请检查服务配置及数据库迁移");
    }
}
