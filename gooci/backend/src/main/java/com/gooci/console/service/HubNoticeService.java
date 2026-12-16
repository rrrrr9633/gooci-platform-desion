package com.gooci.console.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gooci.console.common.BusinessException;
import com.gooci.console.domain.AppOpen;
import com.gooci.console.domain.InboxRecord;
import com.gooci.console.domain.SysUser;
import com.gooci.console.domain.TodoRecord;
import com.gooci.console.domain.UserAppGrant;
import com.gooci.console.mapper.AppOpenMapper;
import com.gooci.console.mapper.InboxRecordMapper;
import com.gooci.console.mapper.SysUserMapper;
import com.gooci.console.mapper.TodoRecordMapper;
import com.gooci.console.mapper.UserAppGrantMapper;
import com.gooci.console.web.dto.HubInboxReq;
import com.gooci.console.web.dto.HubNoticeView;
import com.gooci.console.web.dto.HubTodoDoneReq;
import com.gooci.console.web.dto.HubTodoReq;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 已开通子系统把待办/站内信写入工作台。不是模块总线，也不是人点砖块。
 */
@Service
public class HubNoticeService {

    public static final String HEADER = "X-Gooci-Hub-Secret";
    private static final String PENDING = "0";
    private static final String DONE = "1";
    private static final String UNREAD = "0";

    private final SysUserMapper sysUserMapper;
    private final AppOpenMapper appOpenMapper;
    private final UserAppGrantMapper grantMapper;
    private final TodoRecordMapper todoRecordMapper;
    private final InboxRecordMapper inboxRecordMapper;
    private final String secret;

    public HubNoticeService(
            SysUserMapper sysUserMapper,
            AppOpenMapper appOpenMapper,
            UserAppGrantMapper grantMapper,
            TodoRecordMapper todoRecordMapper,
            InboxRecordMapper inboxRecordMapper,
            @Value("${gooci.hub-notice-secret:}") String hubSecret,
            @Value("${gooci.yanwei-launch-secret:}") String launchSecret) {
        this.sysUserMapper = sysUserMapper;
        this.appOpenMapper = appOpenMapper;
        this.grantMapper = grantMapper;
        this.todoRecordMapper = todoRecordMapper;
        this.inboxRecordMapper = inboxRecordMapper;
        String given = hubSecret == null ? "" : hubSecret.trim();
        this.secret = given.isBlank() ? (launchSecret == null ? "" : launchSecret.trim()) : given;
    }

    public void requireSecret(String given) {
        if (secret.isBlank()) {
            throw new BusinessException("工作台未配置接入密钥");
        }
        if (given == null || !same(secret, given.trim())) {
            throw new BusinessException("接入密钥不对");
        }
    }

    @Transactional
    public HubNoticeView upsertTodo(HubTodoReq req) {
        Scope scope = scope(req.getAppCode(), req.getEnterId(), req.getSenderUid(),
                req.getToUserIds(), req.getToGranted());
        HubNoticeView view = new HubNoticeView();
        int n = 0;
        for (String userId : scope.userIds) {
            TodoRecord row = todoRecordMapper.selectOne(new LambdaQueryWrapper<TodoRecord>()
                    .eq(TodoRecord::getAppCode, scope.appCode)
                    .eq(TodoRecord::getSourceId, req.getSourceId().trim())
                    .eq(TodoRecord::getTmSysUserId, userId)
                    .last("LIMIT 1"));
            boolean insert = row == null;
            if (insert) {
                row = new TodoRecord();
                row.setAppCode(scope.appCode);
                row.setSourceId(req.getSourceId().trim());
                row.setTmSysUserId(userId);
                row.setTsEnterId(scope.enterId);
            }
            row.setBizLine(nz(req.getBizLine()));
            row.setTaskType(nz(req.getTaskType()));
            row.setContent(req.getContent().trim());
            row.setSenderName(nz(req.getSenderName()));
            row.setHandlePath(nz(req.getHandlePath()));
            row.setStatusFlag(PENDING);
            if (insert) todoRecordMapper.insert(row);
            else todoRecordMapper.updateById(row);
            n++;
        }
        view.setWritten(n);
        return view;
    }

    @Transactional
    public HubNoticeView done(HubTodoDoneReq req) {
        List<TodoRecord> rows = todoRecordMapper.selectList(new LambdaQueryWrapper<TodoRecord>()
                .eq(TodoRecord::getAppCode, req.getAppCode().trim())
                .eq(TodoRecord::getSourceId, req.getSourceId().trim())
                .eq(TodoRecord::getStatusFlag, PENDING));
        for (TodoRecord row : rows) {
            row.setStatusFlag(DONE);
            todoRecordMapper.updateById(row);
        }
        HubNoticeView view = new HubNoticeView();
        view.setWritten(rows.size());
        return view;
    }

    @Transactional
    public HubNoticeView writeInbox(HubInboxReq req) {
        Scope scope = scope(req.getAppCode(), req.getEnterId(), req.getSenderUid(),
                req.getToUserIds(), req.getToGranted());
        String sourceId = req.getSourceId() == null ? "" : req.getSourceId().trim();
        LocalDateTime now = LocalDateTime.now();
        HubNoticeView view = new HubNoticeView();
        int n = 0;
        for (String userId : scope.userIds) {
            InboxRecord row = null;
            if (!sourceId.isBlank()) {
                row = inboxRecordMapper.selectOne(new LambdaQueryWrapper<InboxRecord>()
                        .eq(InboxRecord::getAppCode, scope.appCode)
                        .eq(InboxRecord::getSourceId, sourceId)
                        .eq(InboxRecord::getTmSysUserId, userId)
                        .last("LIMIT 1"));
            }
            boolean insert = row == null;
            if (insert) {
                row = new InboxRecord();
                row.setAppCode(scope.appCode);
                row.setSourceId(sourceId.isBlank() ? null : sourceId);
                row.setTmSysUserId(userId);
                row.setTsEnterId(scope.enterId);
                row.setReadFlag(UNREAD);
                row.setSendTime(now);
            }
            row.setAppName(scope.appName);
            row.setContent(req.getContent().trim());
            row.setPublisher(nz(req.getPublisher()));
            if (insert) inboxRecordMapper.insert(row);
            else inboxRecordMapper.updateById(row);
            n++;
        }
        view.setWritten(n);
        return view;
    }

    private Scope scope(String appCode, String enterId, String senderUid,
                        List<String> toUserIds, Boolean toGranted) {
        String code = appCode == null ? "" : appCode.trim();
        if (code.isBlank()) throw new BusinessException("缺少模块编码");
        String enter = nz(enterId);
        if (enter.isBlank() && senderUid != null && !senderUid.isBlank()) {
            SysUser sender = sysUserMapper.selectById(senderUid.trim());
            if (sender != null) enter = nz(sender.getTsEnterId());
        }
        if (enter.isBlank()) throw new BusinessException("缺少企业");
        AppOpen open = appOpenMapper.selectOne(new LambdaQueryWrapper<AppOpen>()
                .eq(AppOpen::getTsEnterId, enter)
                .eq(AppOpen::getAppCode, code)
                .last("LIMIT 1"));
        if (open == null) throw new BusinessException("该模块未开通");
        Set<String> ids = new LinkedHashSet<>();
        if (toUserIds != null) {
            for (String id : toUserIds) {
                if (id != null && !id.isBlank()) ids.add(id.trim());
            }
        }
        boolean granted = toGranted == null || toGranted.booleanValue() || ids.isEmpty();
        if (granted) {
            List<UserAppGrant> grants = grantMapper.selectList(new LambdaQueryWrapper<UserAppGrant>()
                    .eq(UserAppGrant::getTsEnterId, enter)
                    .eq(UserAppGrant::getAppCode, code));
            for (UserAppGrant grant : grants) {
                if (grant.getTmSysUserId() != null && !grant.getTmSysUserId().isBlank()) {
                    ids.add(grant.getTmSysUserId());
                }
            }
        }
        if (ids.isEmpty()) throw new BusinessException("没有可送达的人");
        return new Scope(code, enter, nz(open.getAppName()), ids);
    }

    private boolean same(String expect, String given) {
        byte[] a = expect.getBytes(StandardCharsets.UTF_8);
        byte[] b = given.getBytes(StandardCharsets.UTF_8);
        if (a.length != b.length) return false;
        return MessageDigest.isEqual(a, b);
    }

    private String nz(String value) {
        return value == null ? "" : value.trim();
    }

    private record Scope(String appCode, String enterId, String appName, Set<String> userIds) {
    }
}
