package com.yanwei.qc.web;

import com.yanwei.platform.common.ApiResult;
import com.yanwei.qc.service.QcTplService;
import com.yanwei.qc.web.dto.TplSaveReq;
import com.yanwei.qc.web.dto.TplView;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * @ClassName QcTplController
 * @Description 报告模板。路径挂在 /api/qc/tpls
 */
@RestController
@RequestMapping("/api/qc/tpls")
public class QcTplController {

    private final QcTplService tplService;

    public QcTplController(QcTplService tplService) {
        this.tplService = tplService;
    }

    @GetMapping
    public ApiResult<List<TplView>> list() {
        return ApiResult.ok(tplService.list());
    }

    @GetMapping("/{id}")
    public ApiResult<TplView> one(@PathVariable Long id) {
        return ApiResult.ok(tplService.get(id));
    }

    @PostMapping
    public ApiResult<TplView> create(@RequestBody(required = false) TplSaveReq req) {
        return ApiResult.ok(tplService.create(req));
    }

    @PutMapping("/{id}")
    public ApiResult<TplView> save(@PathVariable Long id, @RequestBody TplSaveReq req) {
        return ApiResult.ok(tplService.save(id, req));
    }

    @PostMapping("/{id}/copy")
    public ApiResult<TplView> copy(@PathVariable Long id) {
        return ApiResult.ok(tplService.copy(id));
    }

    @PutMapping("/{id}/default")
    public ApiResult<TplView> setDefault(@PathVariable Long id) {
        try {
            return ApiResult.ok(tplService.setDefault(id));
        } catch (IllegalArgumentException e) {
            return ApiResult.fail(e.getMessage());
        }
    }

    @PutMapping("/{id}/publish")
    public ApiResult<TplView> publish(@PathVariable Long id) {
        try {
            return ApiResult.ok(tplService.publish(id));
        } catch (IllegalArgumentException e) {
            return ApiResult.fail(e.getMessage());
        }
    }

    @DeleteMapping("/{id}")
    public ApiResult<Boolean> remove(@PathVariable Long id) {
        return ApiResult.ok(tplService.remove(id));
    }
}
