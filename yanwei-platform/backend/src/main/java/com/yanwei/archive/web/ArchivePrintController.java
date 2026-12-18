package com.yanwei.archive.web;

import com.yanwei.archive.service.ArchivePrintService;
import com.yanwei.archive.web.dto.CopiesReq;
import com.yanwei.archive.web.dto.IdListReq;
import com.yanwei.archive.web.dto.PrintItemView;
import com.yanwei.platform.common.ApiResult;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * @ClassName ArchivePrintController
 * @Description 批量打印清单
 */
@RestController
@RequestMapping("/api/archive/print-items")
public class ArchivePrintController {

    private final ArchivePrintService archivePrintService;

    public ArchivePrintController(ArchivePrintService archivePrintService) {
        this.archivePrintService = archivePrintService;
    }

    @GetMapping
    public ApiResult<List<PrintItemView>> list() {
        return ApiResult.ok(archivePrintService.list());
    }

    @PostMapping
    public ApiResult<List<PrintItemView>> add(@RequestBody IdListReq req) {
        return ApiResult.ok(archivePrintService.add(req.getDocIds()));
    }

    @PatchMapping("/{id}")
    public ApiResult<List<PrintItemView>> copies(@PathVariable Long id, @RequestBody CopiesReq req) {
        return ApiResult.ok(archivePrintService.copies(id, req.getCopies()));
    }

    @DeleteMapping("/{id}")
    public ApiResult<List<PrintItemView>> remove(@PathVariable Long id) {
        return ApiResult.ok(archivePrintService.remove(id));
    }

    @PostMapping("/submit")
    public ApiResult<List<PrintItemView>> submit() {
        return ApiResult.ok(archivePrintService.submit());
    }
}
