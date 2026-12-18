package com.yanwei.platform.web;

import com.yanwei.platform.common.ApiResult;
import com.yanwei.platform.service.ActorService;
import com.yanwei.platform.web.dto.ActorRolesReq;
import com.yanwei.platform.web.dto.ActorView;
import com.yanwei.platform.web.dto.RoleSaveReq;
import com.yanwei.platform.web.dto.RoleView;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * @ClassName ActorController
 * @Description 当前人、已跳入的谷器账号、角色入口。路径 /api/me /api/actors /api/roles
 */
@RestController
@RequestMapping("/api")
public class ActorController {

    private final ActorService actors;

    public ActorController(ActorService actors) {
        this.actors = actors;
    }

    @GetMapping("/me")
    public ApiResult<ActorView> me() {
        return ApiResult.ok(actors.me());
    }

    @GetMapping("/actors")
    public ApiResult<List<ActorView>> actors() {
        return ApiResult.ok(actors.listActors());
    }

    @GetMapping("/roles")
    public ApiResult<List<RoleView>> roles() {
        return ApiResult.ok(actors.listRoles());
    }

    @PutMapping("/actors/{id}/roles")
    public ApiResult<ActorView> saveRoles(@PathVariable Long id, @RequestBody ActorRolesReq req) {
        return ApiResult.ok(actors.saveRoles(id, req));
    }

    @PutMapping("/roles/{id}")
    public ApiResult<RoleView> saveRole(@PathVariable Long id, @RequestBody RoleSaveReq req) {
        return ApiResult.ok(actors.saveRole(id, req));
    }
}
