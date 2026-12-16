package com.gooci.console.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gooci.console.common.BusinessException;
import com.gooci.console.domain.OpsAuditLog;
import com.gooci.console.domain.OpsUser;
import com.gooci.console.domain.SysParameter;
import com.gooci.console.mapper.OpsAuditLogMapper;
import com.gooci.console.mapper.OpsUserMapper;
import com.gooci.console.mapper.SysParameterMapper;
import com.gooci.console.security.LoginUserHolder;
import com.gooci.console.service.OpsAuditChain;
import com.gooci.console.service.OpsGovernanceService;
import com.gooci.console.web.dto.OpsAuditBoardView;
import com.gooci.console.web.dto.OpsAuditExportView;
import com.gooci.console.web.dto.OpsAuditRowView;
import com.gooci.console.web.dto.OpsAuditVerifyView;
import com.gooci.console.web.dto.OpsSettingBoardView;
import com.gooci.console.web.dto.OpsSettingRowView;
import com.gooci.console.web.dto.RestoreOpsSettingsCommand;
import com.gooci.console.web.dto.SaveOpsSettingCommand;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * @ClassName OpsGovernanceServiceImpl
 * @Description 审计只追加；平台参数改写留痕并二次确认
 * @author GooCi
 * @date 2026-12-13
 */
@Service
public class OpsGovernanceServiceImpl implements OpsGovernanceService {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final Set<String> PLATFORM_KEYS = Set.of(
            "PLT-CODING", "PLT-UPLOAD", "PLT-LOGIN", "PLT-SESSION", "PLT-AIQUOTA");

    private final OpsAuditLogMapper auditLogMapper;
    private final SysParameterMapper sysParameterMapper;
    private final OpsUserMapper opsUserMapper;

    public OpsGovernanceServiceImpl(
            OpsAuditLogMapper auditLogMapper,
            SysParameterMapper sysParameterMapper,
            OpsUserMapper opsUserMapper) {
        this.auditLogMapper = auditLogMapper;
        this.sysParameterMapper = sysParameterMapper;
        this.opsUserMapper = opsUserMapper;
    }

    @Override
    public OpsAuditBoardView listAudit(Integer hours) {
        requireOps();
        List<OpsAuditLog> logs = loadAudit(hours);
        OpsAuditBoardView board = new OpsAuditBoardView();
        board.setHours(hours);
        board.setCount(logs.size());
        board.setRows(toRows(logs));
        board.setHeadShort(logs.isEmpty() ? "" : OpsAuditChain.shortHash(logs.get(0).getChainHash()));
        return board;
    }

    @Override
    @Transactional
    public OpsAuditExportView exportAudit(Integer hours) {
        OpsUser actor = requireOps();
        List<OpsAuditLog> logs = loadAudit(hours);
        StringBuilder csv = new StringBuilder("\uFEFF序号,时间（上海）,操作人,租户,动作,对象,结果,前序哈希,链哈希\r\n");
        for (OpsAuditLog log : logs) {
            csv.append(log.getSeqNo()).append(',')
                    .append(csvCell(log.getOccurredAt() == null ? "" : log.getOccurredAt().format(STAMP))).append(',')
                    .append(csvCell(log.getActorName())).append(',')
                    .append(csvCell(log.getEnterName())).append(',')
                    .append(csvCell(log.getActionName())).append(',')
                    .append(csvCell(log.getTargetText())).append(',')
                    .append(csvCell(log.getResultText())).append(',')
                    .append(csvCell(log.getPrevHash())).append(',')
                    .append(csvCell(log.getChainHash())).append("\r\n");
        }
        OpsAuditExportView view = new OpsAuditExportView();
        view.setFileName("ops-audit.csv");
        view.setCsv(csv.toString());
        String range = hours == null || hours == 0 ? "全部时间" : "近 " + hours + " 小时";
        append(actor, "—", null, "导出审计日志", range + "，" + logs.size() + " 条", "成功", null);
        return view;
    }

    @Override
    public OpsAuditVerifyView verifyAudit() {
        requireOps();
        List<OpsAuditLog> newestFirst = auditLogMapper.selectList(new LambdaQueryWrapper<OpsAuditLog>()
                .orderByDesc(OpsAuditLog::getSeqNo));
        List<OpsAuditLog> oldestFirst = new ArrayList<>(newestFirst);
        Collections.reverse(oldestFirst);
        int samples = historicalSampleCount(oldestFirst);
        String note = "（全链包含历史样例 " + samples + " 条，列表和导出已排除这些样例。）";
        String prev = OpsAuditChain.GENESIS;
        int index = 0;
        for (OpsAuditLog log : oldestFirst) {
            index++;
            if (log.getSeqNo() == null || log.getSeqNo() != index) {
                return broken(newestFirst, index, "第 " + index + " 条序号不连续。" + note);
            }
            if (!prev.equals(log.getPrevHash())) {
                return broken(newestFirst, index, "第 " + index + " 条前序哈希不一致。" + note);
            }
            if (!digest(log).equals(log.getChainHash())) {
                return broken(newestFirst, index, "第 " + index + " 条内容与链哈希不一致。" + note);
            }
            prev = log.getChainHash();
        }
        OpsAuditVerifyView view = new OpsAuditVerifyView();
        view.setOk(true);
        view.setCount(oldestFirst.size());
        view.setHeadShort(newestFirst.isEmpty() ? "" : OpsAuditChain.shortHash(newestFirst.get(0).getChainHash()));
        view.setMessage((oldestFirst.isEmpty() ? "暂无日志。" : oldestFirst.size() + " 条日志通过全链校验。") + note);
        return view;
    }

    private static String digest(OpsAuditLog log) {
        return OpsAuditChain.digest(log.getPrevHash(), log.getActorName(), log.getEnterName(),
                log.getActionName(), log.getTargetText(), log.getResultText(),
                log.getOccurredAt() == null ? "" : log.getOccurredAt().format(ISO));
    }

    @Override
    @Transactional
    public void append(
            OpsUser actor,
            String enterName,
            String enterId,
            String actionName,
            String targetText,
            String resultText,
            LocalDateTime occurredAt) {
        if (actor == null) {
            throw new BusinessException("未登录");
        }
        // 空链没有可锁的尾行。所有运营事务先锁同一运营账号行，直至外层事务提交或回滚。
        OpsUser anchor = opsUserMapper.selectOne(new LambdaQueryWrapper<OpsUser>()
                .select(OpsUser::getId).orderByAsc(OpsUser::getId).last("LIMIT 1 FOR UPDATE"));
        if (anchor == null) {
            throw new BusinessException("无法锁定审计追加位置");
        }
        OpsAuditLog tail = auditLogMapper.lockTail();
        LocalDateTime at = (occurredAt == null ? LocalDateTime.now(SHANGHAI) : occurredAt).withNano(0);
        String prev = tail == null ? OpsAuditChain.GENESIS : tail.getChainHash();
        long seq = tail == null || tail.getSeqNo() == null ? 1L : tail.getSeqNo() + 1;
        String actorName = actor.getDisplayName() == null || actor.getDisplayName().isBlank()
                ? "系统"
                : actor.getDisplayName() + " · 平台管理员";
        String tenant = blankToDash(enterName);
        String action = requireText(actionName, "动作不能为空");
        String target = targetText == null ? "" : targetText.trim();
        String result = resultText == null || resultText.isBlank() ? "成功" : resultText.trim();
        String hash = OpsAuditChain.digest(prev, actorName, tenant, action, target, result, at.format(ISO));
        OpsAuditLog row = new OpsAuditLog();
        row.setId(UUID.randomUUID().toString());
        row.setSeqNo(seq);
        row.setOccurredAt(at);
        row.setActorName(actorName);
        row.setEnterName(tenant);
        row.setTsEnterId(enterId);
        row.setActionName(action);
        row.setTargetText(target);
        row.setResultText(result);
        row.setPrevHash(prev);
        row.setChainHash(hash);
        row.setCrtTime(LocalDateTime.now(SHANGHAI));
        auditLogMapper.insert(row);
    }

    @Override
    public OpsSettingBoardView listSettings() {
        requireOps();
        return settingBoard();
    }

    @Override
    @Transactional
    public OpsSettingBoardView saveSetting(SaveOpsSettingCommand command) {
        OpsUser ops = requireOps();
        if (command == null || !command.confirm()) {
            throw new BusinessException("改平台参数必须二次确认");
        }
        var spec = com.gooci.console.service.PlatformSetting.of(command.paramKey());
        var next = spec.validate(command.values());
        SysParameter row = platformParam(spec.key);
        if (!changeSetting(ops, row, next, "平台参数修改")) {
            throw new BusinessException("没有变化");
        }
        return settingBoard();
    }

    @Override
    @Transactional
    public OpsSettingBoardView restoreSettings(RestoreOpsSettingsCommand command) {
        OpsUser ops = requireOps();
        if (command == null || !command.confirm()) {
            throw new BusinessException("恢复默认必须二次确认");
        }
        if (command.keys() == null || command.keys().isEmpty()) {
            throw new BusinessException("请选择要恢复的参数");
        }
        Set<String> wanted = new LinkedHashSet<>();
        for (String key : command.keys()) {
            com.gooci.console.service.PlatformSetting.of(key);
            if (!wanted.add(key)) throw new BusinessException("不能重复选择参数");
        }
        int restored = 0;
        for (SysParameter row : platformRows()) {
            if (!wanted.remove(row.getParamCode())) continue;
            var spec = com.gooci.console.service.PlatformSetting.of(row.getParamCode());
            if (changeSetting(ops, row, spec.decode(row.getDefaultValue()), "平台参数恢复默认")) restored++;
        }
        if (!wanted.isEmpty()) throw new BusinessException("所选参数不存在");
        if (restored == 0) throw new BusinessException("没有偏离默认的项");
        return settingBoard();
    }

    private boolean changeSetting(OpsUser ops, SysParameter row, java.util.Map<String, Integer> next, String action) {
        var spec = com.gooci.console.service.PlatformSetting.of(row.getParamCode());
        var previous = spec.decode(row.getParamValue());
        var defaults = spec.decode(row.getDefaultValue());
        if (previous.equals(next)) return false;
        String json = spec.encode(next);
        var update = new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<SysParameter>()
                .eq(SysParameter::getId, row.getId())
                .eq(SysParameter::getParamCode, spec.key)
                .eq(SysParameter::getParamValue, row.getParamValue())
                .eq(SysParameter::getDefaultValue, row.getDefaultValue())
                .set(SysParameter::getParamValue, json)
                .set(SysParameter::getDefaultValue, spec.encode(defaults))
                .set(SysParameter::getUpdUsrId, ops.getId())
                .set(SysParameter::getUpdUsrName, ops.getDisplayName())
                .set(SysParameter::getUpdTime, LocalDateTime.now(SHANGHAI));
        if (sysParameterMapper.update(null, update) != 1) {
            throw new BusinessException("参数已被其他操作修改，请刷新后重试");
        }
        append(ops, "—", null, action, spec.title + " " + spec.encode(previous) + " → " + json, "成功", null);
        return true;
    }

    // 旧初始化只可能在空链写入这一整组。任何一项不符，都不隐藏记录。
    private record Sample(String time, String actor, String tenant, String action, String target, String result) {}

    private static final List<Sample> OLD_PREFIX = List.of(
            new Sample("15:31:12", "系统", "瑞泰包装", "登录失败锁定", "admin 连续 5 次失败", "已锁定"),
            new Sample("16:04:55", "陈立 · 平台管理员", "—", "平台参数修改", "单据编码规则 → 日期段 6 位", "成功"),
            new Sample("17:20:03", "周文 · 销售", "嘉禾食品", "导出运营日报", "2026-12-10", "成功"),
            new Sample("08:12:47", "陈立 · 平台管理员", "华翔精工", "席位告警确认", "32 / 30 超占", "已确认"),
            new Sample("08:41:52", "王雅琴 · 租户管理员", "德邦供应链", "AI 建表确认", "巡检记录 / 3 张表", "成功"),
            new Sample("08:42:10", "王雅琴 · 租户管理员", "德邦供应链", "应用生成", "设备巡检（自建）", "成功"),
            new Sample("08:57:31", "陈立 · 平台管理员", "嘉禾食品", "应用续订", "仓储管理 → 2026-12-18", "成功"),
            new Sample("09:12:04", "陈立 · 平台管理员", "—", "租户冻结", "瑞泰包装 100205", "成功"));

    static int historicalSampleCount(List<OpsAuditLog> oldestFirst) {
        if (oldestFirst.size() < OLD_PREFIX.size() || oldestFirst.get(0).getOccurredAt() == null) return 0;
        LocalDate firstDay = oldestFirst.get(0).getOccurredAt().toLocalDate();
        String prev = OpsAuditChain.GENESIS;
        for (int i = 0; i < OLD_PREFIX.size(); i++) {
            Sample s = OLD_PREFIX.get(i);
            OpsAuditLog log = oldestFirst.get(i);
            LocalDate day = i < 3 ? firstDay : firstDay.plusDays(1);
            if (!Long.valueOf(i + 1L).equals(log.getSeqNo()) || log.getTsEnterId() != null
                    || !day.atTime(java.time.LocalTime.parse(s.time())).equals(log.getOccurredAt())
                    || !s.actor().equals(log.getActorName()) || !s.tenant().equals(log.getEnterName())
                    || !s.action().equals(log.getActionName()) || !s.target().equals(log.getTargetText())
                    || !s.result().equals(log.getResultText()) || !prev.equals(log.getPrevHash())
                    || !digest(log).equals(log.getChainHash())) {
                return 0;
            }
            prev = log.getChainHash();
        }
        return OLD_PREFIX.size();
    }

    private List<OpsAuditLog> loadAudit(Integer hours) {
        if (hours != null && hours < 0) throw new BusinessException("时间范围不能为负数");
        List<OpsAuditLog> prefix = auditLogMapper.selectList(new LambdaQueryWrapper<OpsAuditLog>()
                .orderByAsc(OpsAuditLog::getSeqNo).last("LIMIT 8"));
        int samples = historicalSampleCount(prefix);
        LambdaQueryWrapper<OpsAuditLog> query = new LambdaQueryWrapper<OpsAuditLog>().orderByDesc(OpsAuditLog::getSeqNo);
        if (samples > 0) {
            query.notIn(OpsAuditLog::getId, prefix.stream().map(OpsAuditLog::getId).toList());
        }
        if (hours != null && hours > 0) {
            LocalDateTime end = LocalDateTime.now(SHANGHAI).withNano(0);
            query.between(OpsAuditLog::getOccurredAt, end.minusHours(hours), end);
        }
        return auditLogMapper.selectList(query);
    }

    private List<OpsAuditRowView> toRows(List<OpsAuditLog> logs) {
        List<OpsAuditRowView> rows = new ArrayList<>();
        LocalDate today = LocalDate.now(SHANGHAI);
        for (OpsAuditLog log : logs) {
            OpsAuditRowView row = new OpsAuditRowView();
            row.setSeqNo(log.getSeqNo());
            LocalDateTime at = log.getOccurredAt();
            row.setOccurredAt(at == null ? "" : at.format(STAMP));
            row.setOccurredText(occurredText(at, today));
            row.setActorName(log.getActorName());
            row.setEnterName(blankToDash(log.getEnterName()));
            row.setActionName(log.getActionName());
            row.setTargetText(log.getTargetText());
            row.setResultText(log.getResultText());
            row.setResultTone(tone(log.getResultText()));
            row.setChainHash(log.getChainHash());
            row.setChainShort(OpsAuditChain.shortHash(log.getChainHash()));
            rows.add(row);
        }
        return rows;
    }

    private OpsAuditVerifyView broken(List<OpsAuditLog> newestFirst, int index, String message) {
        OpsAuditVerifyView view = new OpsAuditVerifyView();
        view.setOk(false);
        view.setCount(newestFirst.size());
        view.setBrokenAt(index);
        view.setHeadShort(newestFirst.isEmpty() ? "" : OpsAuditChain.shortHash(newestFirst.get(0).getChainHash()));
        view.setMessage(message);
        return view;
    }

    private OpsSettingBoardView settingBoard() {
        List<OpsSettingRowView> rows = new ArrayList<>();
        int drifted = 0;
        for (SysParameter item : platformRows()) {
            var spec = com.gooci.console.service.PlatformSetting.of(item.getParamCode());
            var values = spec.decode(item.getParamValue());
            var defaults = spec.decode(item.getDefaultValue());
            boolean off = !values.equals(defaults);
            if (off) drifted++;
            rows.add(new OpsSettingRowView(spec.key, spec.title, values, defaults,
                    spec.description, off, spec.fields));
        }
        OpsSettingBoardView board = new OpsSettingBoardView();
        board.setCount(rows.size());
        board.setDriftedCount(drifted);
        board.setRows(rows);
        return board;
    }

    private List<SysParameter> platformRows() {
        return sysParameterMapper.selectList(new LambdaQueryWrapper<SysParameter>()
                .in(SysParameter::getParamCode, PLATFORM_KEYS)
                .orderByAsc(SysParameter::getSortNo)
                .orderByAsc(SysParameter::getParamCode));
    }

    private SysParameter platformParam(String raw) {
        String key = raw == null ? "" : raw.trim();
        if (!PLATFORM_KEYS.contains(key)) {
            throw new BusinessException("不是平台参数");
        }
        SysParameter row = sysParameterMapper.selectOne(new LambdaQueryWrapper<SysParameter>()
                .eq(SysParameter::getParamCode, key));
        if (row == null) {
            throw new BusinessException("参数不存在");
        }
        return row;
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

    private static String occurredText(LocalDateTime at, LocalDate today) {
        if (at == null) {
            return "—";
        }
        LocalDate day = at.toLocalDate();
        String clock = at.format(CLOCK);
        if (day.equals(today)) {
            return "今天 " + clock;
        }
        if (day.equals(today.minusDays(1))) {
            return "昨天 " + clock;
        }
        return at.format(STAMP);
    }

    private static String tone(String result) {
        if (result == null) {
            return "plain";
        }
        if (result.contains("成功")) {
            return "ok";
        }
        if (result.contains("锁定") || result.contains("失败")) {
            return "danger";
        }
        return "warn";
    }

    private static String blankToDash(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }

    private static String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(message);
        }
        return value.trim();
    }

    static String csvCell(String value) {
        String text = value == null ? "" : value;
        // 电子表格可能在判断公式前忽略空白、控制符或 BOM。
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ("=+-@＝＋－＠\t\r\n".indexOf(c) >= 0) {
                text = "'" + text;
                break;
            }
            if (!Character.isSpaceChar(c) && !Character.isISOControl(c)
                    && Character.getType(c) != Character.FORMAT) break;
        }
        return '"' + text.replace("\"", "\"\"") + '"';
    }
}
