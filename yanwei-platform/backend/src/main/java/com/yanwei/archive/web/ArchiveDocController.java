package com.yanwei.archive.web;

import com.yanwei.archive.service.ArchiveDocService;
import com.yanwei.archive.web.dto.DocCreateReq;
import com.yanwei.archive.web.dto.DocView;
import com.yanwei.archive.web.dto.TreeBoardView;
import com.yanwei.platform.common.ApiResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * @ClassName ArchiveDocController
 * @Description 图档库。路径挂在 /api/archive，旁挂时整段切走
 */
@RestController
@RequestMapping("/api/archive")
public class ArchiveDocController {

    private final ArchiveDocService archiveDocService;

    public ArchiveDocController(ArchiveDocService archiveDocService) {
        this.archiveDocService = archiveDocService;
    }

    @GetMapping("/tree")
    public ApiResult<TreeBoardView> tree() {
        return ApiResult.ok(archiveDocService.tree());
    }

    @GetMapping("/docs")
    public ApiResult<List<DocView>> docs(
            @RequestParam(required = false) String kw,
            @RequestParam(required = false) String customer,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String secret,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String tree,
            @RequestParam(required = false) String quick) {
        return ApiResult.ok(archiveDocService.list(kw, customer, category, secret, status, tree, quick));
    }

    @GetMapping("/docs/{id}")
    public ApiResult<DocView> one(@PathVariable Long id) {
        return ApiResult.ok(archiveDocService.get(id));
    }

    @PostMapping("/docs")
    public ApiResult<DocView> create(@RequestBody DocCreateReq req) {
        return ApiResult.ok(archiveDocService.create(req));
    }

    @PutMapping("/docs/{id}/void")
    public ApiResult<DocView> voidDoc(@PathVariable Long id) {
        archiveDocService.voidDoc(id);
        return ApiResult.ok(archiveDocService.get(id));
    }
}
