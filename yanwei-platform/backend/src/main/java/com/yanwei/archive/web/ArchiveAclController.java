package com.yanwei.archive.web;

import com.yanwei.archive.service.ArchiveAclService;
import com.yanwei.archive.web.dto.AclBoardView;
import com.yanwei.archive.web.dto.AclSaveReq;
import com.yanwei.platform.common.ApiResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * @ClassName ArchiveAclController
 * @Description 权限密级
 */
@RestController
@RequestMapping("/api/archive/acl")
public class ArchiveAclController {

    private final ArchiveAclService archiveAclService;

    public ArchiveAclController(ArchiveAclService archiveAclService) {
        this.archiveAclService = archiveAclService;
    }

    @GetMapping
    public ApiResult<AclBoardView> load() {
        return ApiResult.ok(archiveAclService.load());
    }

    @PutMapping
    public ApiResult<AclBoardView> save(@RequestBody AclSaveReq req) {
        return ApiResult.ok(archiveAclService.save(req));
    }

    @PostMapping("/grants")
    public ApiResult<AclBoardView> addGrant() {
        return ApiResult.ok(archiveAclService.addGrant());
    }
}
