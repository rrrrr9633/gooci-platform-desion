package com.gooci.console.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gooci.console.common.BusinessException;
import com.gooci.console.domain.CustomRequest;
import com.gooci.console.domain.CustomRequestAsk;
import com.gooci.console.domain.EnterRecord;
import com.gooci.console.domain.OpsUser;
import com.gooci.console.domain.SysUser;
import com.gooci.console.mapper.CustomRequestAskMapper;
import com.gooci.console.mapper.CustomRequestMapper;
import com.gooci.console.mapper.EnterRecordMapper;
import com.gooci.console.mapper.OpsUserMapper;
import com.gooci.console.mapper.SysUserMapper;
import com.gooci.console.security.LoginUserHolder;
import com.gooci.console.service.CustomRequestService;
import com.gooci.console.web.dto.BackflowOpsRequestCommand;
import com.gooci.console.web.dto.CreateCustomRequestCommand;
import com.gooci.console.web.dto.CustomRequestRowView;
import com.gooci.console.web.dto.OpsRequestBoardView;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * @ClassName CustomRequestServiceImpl
 * @Description 定制需求池读写。回流只能从租户自己提的需求转过来
 * @author GooCi
 * @date 2026-12-13
 */
@Service
public class CustomRequestServiceImpl implements CustomRequestService {

    static final String WAIT = "wait";
    static final String BACKFLOW = "backflow";
    static final String ABSORBED = "absorbed";
    static final String REJECTED = "rejected";

    private final CustomRequestMapper customRequestMapper;
    private final CustomRequestAskMapper customRequestAskMapper;
    private final EnterRecordMapper enterRecordMapper;
    private final SysUserMapper sysUserMapper;
    private final OpsUserMapper opsUserMapper;

    public CustomRequestServiceImpl(
            CustomRequestMapper customRequestMapper,
            CustomRequestAskMapper customRequestAskMapper,
            EnterRecordMapper enterRecordMapper,
            SysUserMapper sysUserMapper,
            OpsUserMapper opsUserMapper) {
        this.customRequestMapper = customRequestMapper;
        this.customRequestAskMapper = customRequestAskMapper;
        this.enterRecordMapper = enterRecordMapper;
        this.sysUserMapper = sysUserMapper;
        this.opsUserMapper = opsUserMapper;
    }

    @Override
    public OpsRequestBoardView listOps() {
        requireOps();
        return board();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OpsRequestBoardView convertToBackflow(BackflowOpsRequestCommand command) {
        OpsUser ops = requireOps();
        String no = command.getReqNo().trim();
        CustomRequest row = customRequestMapper.selectOne(new LambdaQueryWrapper<CustomRequest>()
                .eq(CustomRequest::getReqNo, no));
        if (row == null) {
            throw new BusinessException("需求不存在");
        }
        if (!WAIT.equals(row.getStatusFlag())) {
            throw new BusinessException("这条已经处理过了");
        }
        Long asks = customRequestAskMapper.selectCount(new LambdaQueryWrapper<CustomRequestAsk>()
                .eq(CustomRequestAsk::getRequestId, row.getId()));
        if (asks == null || asks < 1) {
            throw new BusinessException("没有租户提过这条需求，不能转回流申请");
        }
        row.setStatusFlag(BACKFLOW);
        stamp(row, ops.getId(), ops.getDisplayName(), false);
        customRequestMapper.updateById(row);
        return board();
    }

    @Override
    public List<CustomRequestRowView> listMine() {
        SysUser user = requireUser();
        return mineOf(user.getTsEnterId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<CustomRequestRowView> submit(CreateCustomRequestCommand command) {
        SysUser user = requireUser();
        String enterId = user.getTsEnterId();
        if (enterId == null || enterId.isBlank()) {
            throw new BusinessException("未归属企业");
        }
        String content = command.getContent().trim().replaceAll("\\s+", " ");
        if (content.isEmpty()) {
            throw new BusinessException("请填写需求内容");
        }
        String topic = topicKey(content);
        CustomRequest row = customRequestMapper.selectOne(new LambdaQueryWrapper<CustomRequest>()
                .eq(CustomRequest::getTopicKey, topic));
        LocalDateTime now = LocalDateTime.now();
        if (row == null) {
            row = new CustomRequest();
            row.setId(UUID.randomUUID().toString());
            row.setReqNo(nextNo(now.getYear()));
            row.setTopicKey(topic);
            row.setContent(content);
            row.setAskedDate(LocalDate.now().toString());
            row.setStatusFlag(WAIT);
            row.setAskCount(1);
            row.setTsEnterId(enterId);
            stamp(row, user.getId(), user.getDisplayName(), true);
            customRequestMapper.insert(row);
            insertAsk(row.getId(), enterId, user);
            return mineOf(enterId);
        }
        if (ABSORBED.equals(row.getStatusFlag()) || REJECTED.equals(row.getStatusFlag())) {
            throw new BusinessException("同类需求已经处理过了");
        }
        CustomRequestAsk exist = customRequestAskMapper.selectOne(new LambdaQueryWrapper<CustomRequestAsk>()
                .eq(CustomRequestAsk::getRequestId, row.getId())
                .eq(CustomRequestAsk::getTsEnterId, enterId));
        if (exist != null) {
            throw new BusinessException("本企业已提过同一需求");
        }
        insertAsk(row.getId(), enterId, user);
        Long n = customRequestAskMapper.selectCount(new LambdaQueryWrapper<CustomRequestAsk>()
                .eq(CustomRequestAsk::getRequestId, row.getId()));
        row.setAskCount(n == null ? 1 : n.intValue());
        stamp(row, user.getId(), user.getDisplayName(), false);
        customRequestMapper.updateById(row);
        return mineOf(enterId);
    }

    private OpsRequestBoardView board() {
        List<CustomRequest> rows = customRequestMapper.selectList(new LambdaQueryWrapper<CustomRequest>()
                .orderByDesc(CustomRequest::getAskedDate)
                .orderByDesc(CustomRequest::getReqNo));
        OpsRequestBoardView board = new OpsRequestBoardView();
        int wait = 0;
        int back = 0;
        int multi = 0;
        List<CustomRequestRowView> views = new ArrayList<>();
        for (CustomRequest row : rows) {
            views.add(toView(row));
            if (WAIT.equals(row.getStatusFlag())) {
                wait++;
            }
            if (BACKFLOW.equals(row.getStatusFlag())) {
                back++;
            }
            int n = row.getAskCount() == null ? 0 : row.getAskCount();
            if (n >= 3) {
                multi++;
            }
        }
        board.setRows(views);
        board.setReceivedCount(views.size());
        board.setWaitCount(wait);
        board.setBackflowCount(back);
        board.setMultiCount(multi);
        return board;
    }

    private List<CustomRequestRowView> mineOf(String enterId) {
        List<CustomRequestAsk> asks = customRequestAskMapper.selectList(new LambdaQueryWrapper<CustomRequestAsk>()
                .eq(CustomRequestAsk::getTsEnterId, enterId));
        List<CustomRequestRowView> views = new ArrayList<>();
        for (CustomRequestAsk ask : asks) {
            CustomRequest row = customRequestMapper.selectById(ask.getRequestId());
            if (row != null) {
                views.add(toView(row));
            }
        }
        views.sort((a, b) -> {
            int byDate = String.valueOf(b.getAskedDate()).compareTo(String.valueOf(a.getAskedDate()));
            return byDate != 0 ? byDate : b.getReqNo().compareTo(a.getReqNo());
        });
        return views;
    }

    private CustomRequestRowView toView(CustomRequest row) {
        CustomRequestRowView view = new CustomRequestRowView();
        view.setReqNo(row.getReqNo());
        view.setContent(row.getContent());
        view.setAskedDate(row.getAskedDate());
        view.setAskCount(row.getAskCount() == null ? 0 : row.getAskCount());
        view.setStatusFlag(row.getStatusFlag());
        view.setStatusText(statusText(row.getStatusFlag()));
        EnterRecord enter = enterRecordMapper.selectById(row.getTsEnterId());
        view.setEnterName(enter == null ? "—" : enter.getEnterName());
        return view;
    }

    private String statusText(String flag) {
        if (WAIT.equals(flag)) {
            return "待评估";
        }
        if (BACKFLOW.equals(flag)) {
            return "已转回流申请";
        }
        if (ABSORBED.equals(flag)) {
            return "已吸收进产品";
        }
        if (REJECTED.equals(flag)) {
            return "已驳回";
        }
        return flag == null ? "—" : flag;
    }

    private void insertAsk(String requestId, String enterId, SysUser user) {
        CustomRequestAsk ask = new CustomRequestAsk();
        ask.setId(UUID.randomUUID().toString());
        ask.setRequestId(requestId);
        ask.setTsEnterId(enterId);
        LocalDateTime now = LocalDateTime.now();
        ask.setCrtUsrId(user.getId());
        ask.setCrtUsrName(user.getDisplayName());
        ask.setCrtTime(now);
        ask.setUpdUsrId(user.getId());
        ask.setUpdUsrName(user.getDisplayName());
        ask.setUpdTime(now);
        customRequestAskMapper.insert(ask);
    }

    private String nextNo(int year) {
        String prefix = "RQ-" + year + "-";
        List<CustomRequest> rows = customRequestMapper.selectList(new LambdaQueryWrapper<CustomRequest>()
                .likeRight(CustomRequest::getReqNo, prefix));
        int max = 0;
        for (CustomRequest row : rows) {
            String no = row.getReqNo();
            if (no == null || no.length() <= prefix.length()) {
                continue;
            }
            try {
                int n = Integer.parseInt(no.substring(prefix.length()));
                if (n > max) {
                    max = n;
                }
            } catch (NumberFormatException ignored) {
                /* 跳过脏号 */
            }
        }
        return prefix + String.format(Locale.ROOT, "%04d", max + 1);
    }

    private String topicKey(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(content.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void stamp(CustomRequest row, String userId, String name, boolean create) {
        LocalDateTime now = LocalDateTime.now();
        if (create) {
            row.setCrtUsrId(userId);
            row.setCrtUsrName(name);
            row.setCrtTime(now);
        }
        row.setUpdUsrId(userId);
        row.setUpdUsrName(name);
        row.setUpdTime(now);
    }

    private OpsUser requireOps() {
        if (!LoginUserHolder.ops()) {
            throw new BusinessException("未登录");
        }
        String userId = LoginUserHolder.getUserId();
        if (userId == null || userId.isBlank()) {
            throw new BusinessException("未登录");
        }
        OpsUser user = opsUserMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException("用户不存在");
        }
        return user;
    }

    private SysUser requireUser() {
        if (LoginUserHolder.ops()) {
            throw new BusinessException("请用企业账号提出需求");
        }
        String userId = LoginUserHolder.getUserId();
        if (userId == null) {
            throw new BusinessException("未登录");
        }
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException("用户不存在");
        }
        return user;
    }
}
