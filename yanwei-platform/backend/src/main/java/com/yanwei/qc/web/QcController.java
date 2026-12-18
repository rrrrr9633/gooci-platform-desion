package com.yanwei.qc.web;

import com.yanwei.platform.common.ApiResult;
import com.yanwei.qc.service.QcService;
import com.yanwei.qc.web.dto.GenerateReq;
import com.yanwei.qc.web.dto.TaskBoardView;
import com.yanwei.qc.web.dto.TaskCreateReq;
import com.yanwei.qc.web.dto.TaskSaveReq;
import com.yanwei.qc.web.dto.TaskView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * @ClassName QcController
 * @Description 质量检验。路径挂在 /api/qc，旁挂时整段切走
 */
@RestController
@RequestMapping("/api/qc")
public class QcController {

    private final QcService qcService;

    public QcController(QcService qcService) {
        this.qcService = qcService;
    }

    @GetMapping("/tasks")
    public ApiResult<TaskBoardView> board(
            @RequestParam(required = false) String kw,
            @RequestParam(required = false) String cust,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String today,
            @RequestParam(required = false) String overdue,
            @RequestParam(required = false) String day) {
        return ApiResult.ok(qcService.board(kw, cust, type, from, to, status, today, overdue, day));
    }

    @GetMapping("/tasks/{id}")
    public ApiResult<TaskView> one(@PathVariable Long id) {
        return ApiResult.ok(qcService.get(id));
    }

    @PostMapping("/tasks")
    public ApiResult<TaskView> create(@RequestBody TaskCreateReq req) {
        return ApiResult.ok(qcService.create(req));
    }

    @PutMapping("/tasks/{id}")
    public ApiResult<TaskView> save(@PathVariable Long id, @RequestBody TaskSaveReq req) {
        return ApiResult.ok(qcService.save(id, req));
    }

    @PostMapping("/tasks/{id}/generate")
    public ApiResult<TaskView> generate(@PathVariable Long id, @RequestBody(required = false) GenerateReq req) {
        return ApiResult.ok(qcService.generate(id, req));
    }

    @PutMapping("/tasks/{id}/submit")
    public ApiResult<TaskView> submit(@PathVariable Long id) {
        return ApiResult.ok(qcService.submit(id));
    }

    @PutMapping("/tasks/{id}/approve")
    public ApiResult<TaskView> approve(@PathVariable Long id) {
        return ApiResult.ok(qcService.approve(id));
    }

    @PutMapping("/tasks/{id}/reject")
    public ApiResult<TaskView> reject(@PathVariable Long id) {
        return ApiResult.ok(qcService.reject(id));
    }

    @PutMapping("/tasks/{id}/void")
    public ApiResult<TaskView> voidTask(@PathVariable Long id) {
        return ApiResult.ok(qcService.voidTask(id));
    }
}
