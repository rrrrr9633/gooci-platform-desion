package com.gooci.console.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gooci.console.common.YanweiApps;
import com.gooci.console.domain.AppCatalog;
import com.gooci.console.domain.AppOpen;
import com.gooci.console.domain.AppRole;
import com.gooci.console.domain.UserAppGrant;
import com.gooci.console.mapper.AppCatalogMapper;
import com.gooci.console.mapper.AppOpenMapper;
import com.gooci.console.mapper.AppRoleMapper;
import com.gooci.console.mapper.UserAppGrantMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.UUID;

/** 给每个企业写入延伟四块砖，目标指向统一前端。 */
@Service
public class YanweiAppPlant {

    private final AppCatalogMapper appCatalogMapper;
    private final AppOpenMapper appOpenMapper;
    private final AppRoleMapper appRoleMapper;
    private final UserAppGrantMapper userAppGrantMapper;
    private final String yanweiBaseUrl;

    public YanweiAppPlant(
            AppCatalogMapper appCatalogMapper,
            AppOpenMapper appOpenMapper,
            AppRoleMapper appRoleMapper,
            UserAppGrantMapper userAppGrantMapper,
            @Value("${gooci.yanwei-base-url:}") String yanweiBaseUrl) {
        this.appCatalogMapper = appCatalogMapper;
        this.appOpenMapper = appOpenMapper;
        this.appRoleMapper = appRoleMapper;
        this.userAppGrantMapper = userAppGrantMapper;
        this.yanweiBaseUrl = yanweiBaseUrl == null ? "" : yanweiBaseUrl.trim();
    }

    public void plant(String enterId, String userId) {
        if (enterId == null || enterId.isBlank()) {
            return;
        }
        for (YanweiApps.App app : YanweiApps.ALL) {
            AppCatalog catalog = appCatalogMapper.findAny(app.code());
            if (catalog != null && "1".equals(catalog.getDeleted())) {
                continue;
            }
            String entry = "/workbench/ext/" + app.code();
            String target = YanweiApps.href(yanweiBaseUrl, app.code());
            upsertOpen(enterId, userId, app, entry, target.isBlank() ? null : target);
            ensureRole(enterId, userId, app.code());
            if (userId != null && !userId.isBlank()) {
                ensureGrant(enterId, userId, app);
            }
        }
    }

    private void upsertOpen(String enterId, String userId, YanweiApps.App app, String entry, String target) {
        AppOpen exist = appOpenMapper.findAny(enterId, app.code());
        LocalDateTime now = LocalDateTime.now();
        if (exist != null) {
            if ("1".equals(exist.getDeleted())) {
                return;
            }
            exist.setAppName(app.name());
            exist.setSortNo(app.sortNo());
            exist.setEntryPath(entry);
            exist.setHideFlag("0");
            if (target != null && !target.equals(exist.getTargetUrl())) {
                exist.setTargetUrl(target);
            }
            exist.setUpdUsrId(userId);
            exist.setUpdTime(now);
            appOpenMapper.updateById(exist);
            return;
        }
        AppOpen open = new AppOpen();
        open.setId(UUID.randomUUID().toString());
        open.setAppCode(app.code());
        open.setAppName(app.name());
        open.setSortNo(app.sortNo());
        open.setHideFlag("0");
        open.setEntryPath(entry);
        open.setTargetUrl(target);
        open.setTsEnterId(enterId);
        open.setCrtUsrId(userId);
        open.setCrtTime(now);
        open.setUpdUsrId(userId);
        open.setUpdTime(now);
        try {
            appOpenMapper.insert(open);
        } catch (DuplicateKeyException ignored) {
            // 软删行仍占唯一键，种子不再插
        }
    }

    private void ensureRole(String enterId, String userId, String appCode) {
        Long count = appRoleMapper.selectCount(new LambdaQueryWrapper<AppRole>()
                .eq(AppRole::getTsEnterId, enterId)
                .eq(AppRole::getAppCode, appCode)
                .eq(AppRole::getRoleKind, "FUNC")
                .eq(AppRole::getRoleName, "超级管理员"));
        if (count != null && count > 0) {
            return;
        }
        AppRole role = new AppRole();
        role.setId(UUID.randomUUID().toString());
        role.setAppCode(appCode);
        role.setRoleKind("FUNC");
        role.setRoleName("超级管理员");
        role.setSortNo(10);
        role.setTsEnterId(enterId);
        role.setCrtUsrId(userId);
        role.setCrtTime(LocalDateTime.now());
        appRoleMapper.insert(role);
    }

    private void ensureGrant(String enterId, String userId, YanweiApps.App app) {
        Long count = userAppGrantMapper.selectCount(new LambdaQueryWrapper<UserAppGrant>()
                .eq(UserAppGrant::getTmSysUserId, userId)
                .eq(UserAppGrant::getAppCode, app.code()));
        if (count != null && count > 0) {
            return;
        }
        UserAppGrant grant = new UserAppGrant();
        grant.setId(UUID.randomUUID().toString());
        grant.setTmSysUserId(userId);
        grant.setAppCode(app.code());
        grant.setAppName(app.name());
        grant.setFuncRoleName("超级管理员");
        grant.setTsEnterId(enterId);
        grant.setCrtUsrId(userId);
        grant.setCrtTime(LocalDateTime.now());
        userAppGrantMapper.insert(grant);
    }
}
