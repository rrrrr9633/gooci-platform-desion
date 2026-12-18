package com.yanwei.qc.web;

import com.yanwei.platform.common.ApiResult;
import com.yanwei.qc.service.QcStdService;
import com.yanwei.qc.web.dto.GradeReq;
import com.yanwei.qc.web.dto.SaveStdReq;
import com.yanwei.qc.web.dto.StdBoardView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * @ClassName QcStdController
 * @Description 检验标准区间。路径挂在 /api/qc/std
 */
@RestController
@RequestMapping("/api/qc/std")
public class QcStdController {

    private final QcStdService stdService;

    public QcStdController(QcStdService stdService) {
        this.stdService = stdService;
    }

    @GetMapping
    public ApiResult<StdBoardView> board(
            @RequestParam(required = false) String grade,
            @RequestParam(required = false) String prod) {
        return ApiResult.ok(stdService.board(grade, prod));
    }

    @PostMapping("/grades")
    public ApiResult<StdBoardView> addGrade(@RequestBody GradeReq req) {
        return ApiResult.ok(stdService.addGrade(req));
    }

    @PutMapping
    public ApiResult<StdBoardView> save(@RequestBody SaveStdReq req) {
        return ApiResult.ok(stdService.save(req));
    }

    @PostMapping("/publish")
    public ApiResult<StdBoardView> publish(@RequestBody SaveStdReq req) {
        return ApiResult.ok(stdService.publish(req));
    }
}
