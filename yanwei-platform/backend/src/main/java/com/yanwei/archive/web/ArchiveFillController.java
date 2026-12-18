package com.yanwei.archive.web;

import com.yanwei.archive.service.FillService;
import com.yanwei.archive.web.dto.FillAnchorView;
import com.yanwei.archive.web.dto.FillDocView;
import com.yanwei.archive.web.dto.FillOcrReq;
import com.yanwei.archive.web.dto.FillSaveReq;
import com.yanwei.archive.web.dto.FillTplView;
import com.yanwei.platform.common.ApiResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * @ClassName ArchiveFillController
 * @Description 图纸填参。路径挂在 /api/archive/fill
 */
@RestController
@RequestMapping("/api/archive/fill")
public class ArchiveFillController {

    private final FillService fillService;

    public ArchiveFillController(FillService fillService) {
        this.fillService = fillService;
    }

    @GetMapping("/docs")
    public ApiResult<List<FillDocView>> docs(
            @RequestParam(required = false) String tree,
            @RequestParam(required = false) String kw) {
        return ApiResult.ok(fillService.docs(tree, kw));
    }

    @GetMapping("/tpls")
    public ApiResult<List<FillTplView>> list(
            @RequestParam(required = false) Long docId,
            @RequestParam(required = false) String dwg) {
        return ApiResult.ok(fillService.list(docId, dwg));
    }

    @GetMapping("/tpls/{id}")
    public ApiResult<FillTplView> one(@PathVariable Long id) {
        return ApiResult.ok(fillService.get(id));
    }

    @PostMapping("/tpls")
    public ApiResult<FillTplView> create(@RequestBody FillSaveReq req) {
        try {
            return ApiResult.ok(fillService.create(req));
        } catch (Exception e) {
            return ApiResult.fail(e.getMessage());
        }
    }

    @PutMapping("/tpls/{id}")
    public ApiResult<FillTplView> save(@PathVariable Long id, @RequestBody FillSaveReq req) {
        return ApiResult.ok(fillService.save(id, req));
    }

    @PutMapping("/tpls/{id}/confirm")
    public ApiResult<FillTplView> confirm(@PathVariable Long id) {
        return ApiResult.ok(fillService.confirm(id));
    }

    @PostMapping("/ocr")
    public ApiResult<List<FillAnchorView>> ocr(@RequestBody FillOcrReq req) {
        return ApiResult.ok(fillService.ocr(req));
    }

    @PostMapping("/ingest")
    public ApiResult<FillTplView> ingest(
            @RequestParam("file") MultipartFile file,
            @RequestParam Long docId) {
        try {
            return ApiResult.ok(fillService.ingest(file, docId));
        } catch (Exception e) {
            return ApiResult.fail(e.getMessage());
        }
    }
}
