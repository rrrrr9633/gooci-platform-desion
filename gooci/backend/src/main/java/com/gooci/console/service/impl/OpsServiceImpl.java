package com.gooci.console.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gooci.console.common.BusinessException;
import com.gooci.console.common.ExtTargetSupport;
import com.gooci.console.domain.AppCatalog;
import com.gooci.console.domain.AppOpen;
import com.gooci.console.domain.AppRole;
import com.gooci.console.domain.DeptRecord;
import com.gooci.console.domain.EnterRecord;
import com.gooci.console.domain.OpsUser;
import com.gooci.console.domain.SysMenu;
import com.gooci.console.domain.SysParameter;
import com.gooci.console.domain.SysUser;
import com.gooci.console.domain.UserAppGrant;
import com.gooci.console.mapper.AppCatalogMapper;
import com.gooci.console.mapper.AppOpenMapper;
import com.gooci.console.mapper.AppRoleMapper;
import com.gooci.console.mapper.DeptRecordMapper;
import com.gooci.console.mapper.EnterRecordMapper;
import com.gooci.console.mapper.OpsUserMapper;
import com.gooci.console.mapper.SysMenuMapper;
import com.gooci.console.mapper.SysParameterMapper;
import com.gooci.console.mapper.SysUserMapper;
import com.gooci.console.mapper.UserAppGrantMapper;
import com.gooci.console.security.LoginUserHolder;
import com.gooci.console.security.TokenSupport;
import com.gooci.console.service.OpsService;
import com.gooci.console.web.dto.CreateOpsCoreAppCommand;
import com.gooci.console.web.dto.CreateOpsEnterCommand;
import com.gooci.console.web.dto.HoldOpsEnterCommand;
import com.gooci.console.web.dto.ImplantOpsAppCommand;
import com.gooci.console.web.dto.LoginCommand;
import com.gooci.console.web.dto.OpsAppRowView;
import com.gooci.console.web.dto.OpsCatalogBoardView;
import com.gooci.console.web.dto.OpsCatalogRowView;
import com.gooci.console.web.dto.OpsChangeRowView;
import com.gooci.console.web.dto.OpsEnterRowView;
import com.gooci.console.web.dto.OpsIconRowView;
import com.gooci.console.web.dto.OpsSessionView;
import com.gooci.console.web.dto.OpsSiteView;
import com.gooci.console.web.dto.RegisterOpsTenantAppCommand;
import com.gooci.console.web.dto.RemoveOpsAppCommand;
import com.gooci.console.web.dto.RetireOpsCatalogCommand;
import com.gooci.console.web.dto.RetireOpsEnterCommand;
import com.gooci.console.web.dto.SaveOpsAppCommand;
import com.gooci.console.web.dto.SaveOpsCatalogCommand;
import com.gooci.console.web.dto.SaveOpsSiteCommand;
import com.gooci.console.web.dto.UnholdOpsEnterCommand;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * @ClassName OpsServiceImpl
 * @Description 厂商运营台读写。不进企业菜单
 * @author GooCi
 * @date 2026-03-26
 */
@Service
public class OpsServiceImpl implements OpsService {

    private static final String ADMIN_ROLE = "企业管理员";
    private static final Set<String> HOLD_REASONS = Set.of("欠费", "恶意", "客户要求", "合同终止");
    private static final String KIND_CORE = "CORE";
    private static final String KIND_TENANT = "TENANT";
    private static final Set<String> CATALOG_STATUS = Set.of("listed", "gray", "draft", "off");

    private final OpsUserMapper opsUserMapper;
    private final EnterRecordMapper enterRecordMapper;
    private final AppOpenMapper appOpenMapper;
    private final AppCatalogMapper appCatalogMapper;
    private final AppRoleMapper appRoleMapper;
    private final SysMenuMapper sysMenuMapper;
    private final SysParameterMapper sysParameterMapper;
    private final SysUserMapper sysUserMapper;
    private final UserAppGrantMapper userAppGrantMapper;
    private final DeptRecordMapper deptRecordMapper;
    private final PasswordEncoder passwordEncoder;
    private final TokenSupport tokenSupport;
    private final ExtTargetSupport.Policy targetPolicy;
    private final boolean aiHubLocalForward;

    public OpsServiceImpl(
            OpsUserMapper opsUserMapper,
            EnterRecordMapper enterRecordMapper,
            AppOpenMapper appOpenMapper,
            AppCatalogMapper appCatalogMapper,
            AppRoleMapper appRoleMapper,
            SysMenuMapper sysMenuMapper,
            SysParameterMapper sysParameterMapper,
            SysUserMapper sysUserMapper,
            UserAppGrantMapper userAppGrantMapper,
            DeptRecordMapper deptRecordMapper,
            PasswordEncoder passwordEncoder,
            TokenSupport tokenSupport,
            @Value("${gooci.ext-allow-hosts:}") String allowHosts,
            @Value("${gooci.ext-public-https-only:false}") boolean publicHttpsOnly,
            @Value("${gooci.ai-hub-local-forward:false}") boolean aiHubLocalForward) {
        this.opsUserMapper = opsUserMapper;
        this.enterRecordMapper = enterRecordMapper;
        this.appOpenMapper = appOpenMapper;
        this.appCatalogMapper = appCatalogMapper;
        this.appRoleMapper = appRoleMapper;
        this.sysMenuMapper = sysMenuMapper;
        this.sysParameterMapper = sysParameterMapper;
        this.sysUserMapper = sysUserMapper;
        this.userAppGrantMapper = userAppGrantMapper;
        this.deptRecordMapper = deptRecordMapper;
        this.passwordEncoder = passwordEncoder;
        this.tokenSupport = tokenSupport;
        this.targetPolicy = ExtTargetSupport.policy(allowHosts, publicHttpsOnly);
        this.aiHubLocalForward = aiHubLocalForward;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.gooci.console.service.PlatformPolicies platformPolicies;

    @org.springframework.beans.factory.annotation.Autowired
    private com.gooci.console.service.OpsGovernanceService governance;

    @Override
    @Transactional
    public OpsSessionView login(LoginCommand command) {
        if (command.getLoginName() == null || command.getLoginName().isBlank()) {
            throw new BusinessException("账号不能为空");
        }
        OpsUser user = opsUserMapper.selectOne(new LambdaQueryWrapper<OpsUser>()
                .eq(OpsUser::getLoginName, command.getLoginName().trim()));
        if (user == null || !platformPolicies.verifyLogin("ops:" + user.getId(),
                () -> passwordEncoder.matches(command.getLoginPassword(), user.getLoginPassword()))) {
            throw new BusinessException("账号或密码错误");
        }
        OpsSessionView session = toSession(user, tokenSupport.issue(user.getId(), "ops"));
        governance.append(user, "—", null, "运营登录", "运营工作台", "成功", null);
        return session;
    }

    @Override
    public OpsSessionView session() {
        return toSession(requireOps(), null);
    }

    @Override
    public OpsSiteView loadSite() {
        requireOps();
        return siteView();
    }

    @Override
    @Transactional
    public OpsSiteView saveSite(SaveOpsSiteCommand command) {
        OpsUser ops = requireOps();
        String phone = command.getServicePhone() == null ? "" : command.getServicePhone().trim();
        SysParameter parameter = sysParameterMapper.selectOne(new LambdaQueryWrapper<SysParameter>()
                .eq(SysParameter::getParamCode, "SERVICE_PHONE"));
        if (parameter == null) {
            throw new BusinessException("客服电话参数不存在");
        }
        parameter.setParamValue(phone);
        parameter.setUpdUsrId(ops.getId());
        parameter.setUpdUsrName(ops.getDisplayName());
        parameter.setUpdTime(LocalDateTime.now());
        sysParameterMapper.updateById(parameter);
        return siteView();
    }

    @Override
    public List<OpsEnterRowView> listEnters() {
        requireOps();
        List<EnterRecord> enters = enterRecordMapper.selectList(new LambdaQueryWrapper<EnterRecord>()
                .orderByDesc(EnterRecord::getCrtTime));
        List<AppOpen> opens = appOpenMapper.selectList(new LambdaQueryWrapper<AppOpen>());
        Map<String, int[]> counts = new LinkedHashMap<>();
        Map<String, List<String>> names = new LinkedHashMap<>();
        for (AppOpen open : opens) {
            if (!implanted(open)) {
                continue;
            }
            int[] pair = counts.computeIfAbsent(open.getTsEnterId(), key -> new int[2]);
            pair[0]++;
            if (!"1".equals(open.getHideFlag())) {
                pair[1]++;
            }
            String label = open.getAppName() == null || open.getAppName().isBlank()
                    ? open.getAppCode() : open.getAppName();
            names.computeIfAbsent(open.getTsEnterId(), key -> new ArrayList<>()).add(label);
        }
        Map<String, LocalDateTime> lastLogins = lastLogins();
        List<OpsEnterRowView> rows = new ArrayList<>();
        for (EnterRecord enter : enters) {
            int[] pair = counts.getOrDefault(enter.getId(), new int[2]);
            rows.add(toEnterRow(enter, pair, names.getOrDefault(enter.getId(), List.of()), lastLogins.get(enter.getId())));
        }
        return rows;
    }

    @Override
    @Transactional
    public OpsEnterRowView createEnter(CreateOpsEnterCommand command) {
        OpsUser ops = requireOps();
        String enterName = command.getEnterName().trim();
        String mobile = command.getAdminMobile().trim();
        if (!mobile.matches("1\\d{10}")) {
            throw new BusinessException("请填写正确的手机号");
        }
        String password = command.getLoginPassword().trim();
        if (password.length() < 6) {
            throw new BusinessException("密码至少6位");
        }
        Long existUser = sysUserMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getLoginName, mobile));
        if (existUser != null && existUser > 0) {
            throw new BusinessException("该手机号已注册工作台账号");
        }
        String code = nextEnterCode(command.getEnterCode());
        LocalDateTime now = LocalDateTime.now();
        EnterRecord enter = new EnterRecord();
        enter.setId(UUID.randomUUID().toString());
        enter.setEnterCode(code);
        enter.setEnterName(enterName);
        enter.setCertStatus("0");
        enter.setHoldFlag("0");
        enter.setIndustryName(trimToNull(command.getIndustryName()));
        enter.setProvinceName(trimToNull(command.getProvinceName()));
        enter.setCityName(trimToNull(command.getCityName()));
        enter.setDistrictName(trimToNull(command.getDistrictName()));
        enter.setAddressText(trimToNull(command.getAddressText()));
        enter.setRegionText(regionText(enter));
        String contact = trimToNull(command.getContactName());
        enter.setContactName(contact == null ? command.getAdminName().trim() : contact);
        enter.setContactMobile(mobile);
        enter.setExpireDate(parseDate(command.getExpireDate(), "到期日"));
        enter.setSeatUsed(command.getSeatUsed());
        enter.setSeatLimit(command.getSeatLimit());
        enter.setStorageUsedGb(command.getStorageUsedGb());
        enter.setStorageLimitGb(command.getStorageLimitGb());
        enter.setSettleMode(trimToNull(command.getSettleMode()));
        enter.setSalesOwner(trimToNull(command.getSalesOwner()));
        enter.setRegisterTime(now);
        enter.setBizCertStatus("0");
        enter.setBankCertStatus("0");
        enter.setCertEnterName(enterName);
        enter.setTsEnterId(enter.getId());
        enter.setCrtUsrId(ops.getId());
        enter.setCrtUsrName(ops.getDisplayName());
        enter.setCrtTime(now);
        enterRecordMapper.insert(enter);
        DeptRecord dept = new DeptRecord();
        dept.setId(UUID.randomUUID().toString());
        dept.setDeptCode("DEFAULT");
        dept.setDeptName("默认部门");
        dept.setEnableFlag("1");
        dept.setSortNo(10);
        dept.setTsEnterId(enter.getId());
        dept.setCrtUsrId(ops.getId());
        dept.setCrtUsrName(ops.getDisplayName());
        dept.setCrtTime(now);
        deptRecordMapper.insert(dept);
        SysUser user = new SysUser();
        user.setId(UUID.randomUUID().toString());
        user.setLoginName(mobile);
        user.setLoginPassword(passwordEncoder.encode(password));
        user.setDisplayName(command.getAdminName().trim());
        user.setMobile(mobile);
        user.setRoleName(ADMIN_ROLE);
        user.setTsEnterId(enter.getId());
        user.setCrtUsrId(ops.getId());
        user.setCrtUsrName(ops.getDisplayName());
        user.setCrtTime(now);
        sysUserMapper.insert(user);
        auditTenant(ops, enter, "创建租户");
        return toEnterRow(enter, new int[2], List.of(), null);
    }

    private void auditTenant(OpsUser ops, EnterRecord enter, String action) {
        governance.append(ops, enter.getEnterName(), enter.getId(), action,
                "租户编码 " + enter.getEnterCode(), "成功", null);
    }

    @Override
    @Transactional
    public OpsEnterRowView holdEnter(HoldOpsEnterCommand command) {
        OpsUser ops = requireOps();
        if (!HOLD_REASONS.contains(command.getReason().trim())) {
            throw new BusinessException("人工续费原因只能是欠费、恶意、客户要求或合同终止");
        }
        EnterRecord enter = requireEnter(command.getEnterId());
        enter.setHoldFlag("1");
        enter.setHoldReason(command.getReason().trim());
        enter.setHoldUntil(parseDate(command.getUntilDate(), "复核日"));
        enter.setHoldRemark(command.getRemark().trim());
        stamp(enter, ops);
        if (enterRecordMapper.updateById(enter) != 1) throw new BusinessException("租户冻结失败");
        auditTenant(ops, enter, "租户冻结");
        return enterRow(enter);
    }

    @Override
    @Transactional
    public OpsEnterRowView unholdEnter(UnholdOpsEnterCommand command) {
        OpsUser ops = requireOps();
        EnterRecord enter = requireEnter(command.getEnterId());
        enter.setHoldFlag("0");
        enter.setHoldReason(null);
        enter.setHoldUntil(null);
        enter.setHoldRemark(command.getRemark().trim());
        stamp(enter, ops);
        if (enterRecordMapper.updateById(enter) != 1) throw new BusinessException("租户解冻失败");
        auditTenant(ops, enter, "租户解冻");
        return enterRow(enter);
    }

    @Override
    @Transactional
    public void retireEnter(RetireOpsEnterCommand command) {
        OpsUser ops = requireOps();
        EnterRecord enter = requireEnter(command.getEnterId());
        if (!command.getEnterCode().trim().equals(enter.getEnterCode())) {
            throw new BusinessException("租户编码不一致，未注销");
        }
        enter.setHoldRemark(command.getRemark().trim());
        stamp(enter, ops);
        enterRecordMapper.updateById(enter);
        if (enterRecordMapper.deleteById(enter.getId()) != 1) throw new BusinessException("租户注销失败");
        auditTenant(ops, enter, "租户注销");
    }

    @Override
    public List<OpsAppRowView> listApps(String enterId) {
        requireOps();
        return appsOf(enterId);
    }

    @Override
    @Transactional
    public List<OpsAppRowView> saveApp(SaveOpsAppCommand command) {
        OpsUser ops = requireOps();
        EnterRecord enter = enterRecordMapper.selectById(command.getEnterId());
        if (enter == null) {
            throw new BusinessException("企业不存在");
        }
        AppOpen open = appOpenMapper.selectOne(new LambdaQueryWrapper<AppOpen>()
                .eq(AppOpen::getTsEnterId, enter.getId())
                .eq(AppOpen::getAppCode, command.getAppCode().trim()));
        if (open == null) {
            throw new BusinessException("该企业未植入此模块");
        }
        String hide = "1".equals(command.getHideFlag()) ? "1" : "0";
        String target = command.getTargetUrl() == null ? "" : command.getTargetUrl().trim();
        if (!target.isBlank()) {
            checkTarget(open.getAppCode(), target);
        }
        open.setHideFlag(hide);
        open.setTargetUrl(target);
        open.setUpdTime(LocalDateTime.now());
        if (appOpenMapper.updateById(open) != 1) throw new BusinessException("应用更新失败");
        governance.append(ops, enter.getEnterName(), enter.getId(), "应用配置更新",
                open.getAppCode() + ("1".equals(hide) ? "（隐藏）" : "（显示）"), "成功", null);
        return appsOf(enter.getId());
    }

    @Override
    @Transactional
    public List<OpsAppRowView> implant(ImplantOpsAppCommand command) {
        OpsUser ops = requireOps();
        EnterRecord enter = enterRecordMapper.selectById(command.getEnterId());
        if (enter == null) {
            throw new BusinessException("企业不存在");
        }
        String code = command.getAppCode().trim();
        if (!code.matches("[A-Za-z0-9_-]{2,50}")) {
            throw new BusinessException("模块代码只允许 2–50 位字母、数字、下划线或短横线");
        }
        AppCatalog catalog = appCatalogMapper.lockAny(code);
        if (catalog == null) {
            throw new BusinessException("请从应用中心选择应用");
        }
        if ("1".equals(catalog.getDeleted())) {
            throw new BusinessException("该应用已废弃，不能开通");
        }
        String status = catalog.getStatusFlag() == null || catalog.getStatusFlag().isBlank()
                ? "listed" : catalog.getStatusFlag();
        if ("draft".equals(status) || "off".equals(status)) {
            throw new BusinessException("草稿或停用的应用不能开通");
        }
        if (KIND_TENANT.equals(catalog.getAppKind()) && !enter.getId().equals(catalog.getTsEnterId())) {
            throw new BusinessException("该客户自研不属于本租户");
        }
        String name = command.getAppName() == null || command.getAppName().isBlank()
                ? catalog.getAppName()
                : command.getAppName().trim();
        if (name == null || name.isBlank()) {
            throw new BusinessException("应用名称为空");
        }
        String entry = catalogEntry(code, command.getEntryPath() == null || command.getEntryPath().isEmpty()
                ? catalog.getEntryPath() : command.getEntryPath());
        String target = command.getTargetUrl() == null ? "" : command.getTargetUrl().trim();
        if (!target.isBlank()) {
            checkTarget(code, target);
        }
        AppOpen open = appOpenMapper.findAny(enter.getId(), code);
        LocalDateTime now = LocalDateTime.now();
        if (open == null) {
            open = new AppOpen();
            open.setId(UUID.randomUUID().toString());
            open.setAppCode(code);
            open.setAppName(name);
            open.setSortNo(nextSort(enter.getId()));
            open.setHideFlag("0");
            open.setEntryPath(entry);
            open.setTargetUrl(target);
            open.setTsEnterId(enter.getId());
            open.setCrtUsrId(ops.getId());
            open.setCrtUsrName(ops.getDisplayName());
            open.setCrtTime(now);
            open.setUpdUsrId(ops.getId());
            open.setUpdUsrName(ops.getDisplayName());
            open.setUpdTime(now);
            appOpenMapper.insert(open);
        } else {
            if ("1".equals(open.getDeleted())) {
                appOpenMapper.restoreById(open.getId());
                open.setDeleted("0");
            }
            open.setAppName(name);
            open.setEntryPath(entry);
            open.setTargetUrl(target);
            open.setHideFlag("0");
            open.setUpdUsrId(ops.getId());
            open.setUpdUsrName(ops.getDisplayName());
            open.setUpdTime(now);
            if (appOpenMapper.updateById(open) != 1) throw new BusinessException("应用开通失败");
        }
        ensureCoreCatalog(open, ops);
        governance.append(ops, enter.getEnterName(), enter.getId(), "开通应用", code, "成功", null);
        return appsOf(enter.getId());
    }

    @Override
    @Transactional
    public List<OpsAppRowView> removeApp(RemoveOpsAppCommand command) {
        OpsUser ops = requireOps();
        EnterRecord enter = enterRecordMapper.selectById(command.getEnterId());
        if (enter == null) {
            throw new BusinessException("企业不存在");
        }
        AppOpen open = appOpenMapper.selectOne(new LambdaQueryWrapper<AppOpen>()
                .eq(AppOpen::getTsEnterId, enter.getId())
                .eq(AppOpen::getAppCode, command.getAppCode().trim()));
        if (open == null || !implanted(open)) {
            throw new BusinessException("该企业未植入此模块");
        }
        if (!"1".equals(open.getHideFlag())) {
            throw new BusinessException("请先关闭对客并保存，再删除");
        }
        if (appOpenMapper.deleteById(open.getId()) != 1) throw new BusinessException("移除应用失败");
        governance.append(ops, enter.getEnterName(), enter.getId(), "移除应用", open.getAppCode(), "成功", null);
        return appsOf(enter.getId());
    }

    @Override
    @Transactional
    public OpsCatalogBoardView listCatalog() {
        requireOps();
        syncCatalogFromOpens();
        return catalogBoard();
    }

    @Override
    @Transactional
    public OpsCatalogBoardView createCoreApp(CreateOpsCoreAppCommand command) {
        OpsUser ops = requireOps();
        String code = requireAppCode(command.getAppCode());
        rejectRetiredCode(code);
        if (findCatalog(code) != null) {
            throw new BusinessException("应用码已存在");
        }
        AppCatalog row = new AppCatalog();
        row.setId(UUID.randomUUID().toString());
        row.setAppCode(code);
        row.setShortCode(code);
        row.setAppName(command.getAppName().trim());
        row.setAppKind(KIND_CORE);
        row.setVersionText(trimToNull(command.getVersionText()));
        row.setEntryPath(catalogEntry(code, command.getEntryPath()));
        row.setStatusFlag("draft");
        stampCatalog(row, ops, true);
        appCatalogMapper.insert(row);
        governance.append(ops, "—", null, "创建平台应用", code, "成功", null);
        return catalogBoard();
    }

    @Override
    @Transactional
    public OpsCatalogBoardView registerTenantApp(RegisterOpsTenantAppCommand command) {
        OpsUser ops = requireOps();
        EnterRecord enter = enterRecordMapper.selectById(command.getEnterId());
        if (enter == null) {
            throw new BusinessException("企业不存在");
        }
        String shortCode = requireAppCode(command.getShortCode());
        String prefix = enter.getEnterCode() == null || enter.getEnterCode().isBlank()
                ? enter.getId().replace("-", "").substring(0, 8)
                : enter.getEnterCode().trim();
        String code = prefix + "_" + shortCode;
        if (!code.matches("[A-Za-z0-9_-]{2,50}")) {
            throw new BusinessException("全局应用码须为 2–50 位字母、数字、下划线或短横线");
        }
        rejectRetiredCode(code);
        if (findCatalog(code) != null) {
            throw new BusinessException("该租户已登记此短码");
        }
        String status = command.getStatusFlag() == null || command.getStatusFlag().isBlank()
                ? "listed" : command.getStatusFlag().trim();
        if (!Set.of("listed", "gray", "off").contains(status)) {
            throw new BusinessException("客户自研状态只允许已上架、灰度或停用");
        }
        AppCatalog row = new AppCatalog();
        row.setId(UUID.randomUUID().toString());
        row.setAppCode(code);
        row.setShortCode(shortCode);
        row.setAppName(command.getAppName().trim());
        row.setAppKind(KIND_TENANT);
        row.setVersionText(trimToNull(command.getVersionText()));
        row.setEntryPath(catalogEntry(code, command.getEntryPath()));
        row.setStatusFlag(status);
        row.setTsEnterId(enter.getId());
        stampCatalog(row, ops, true);
        appCatalogMapper.insert(row);
        governance.append(ops, enter.getEnterName(), enter.getId(), "登记租户应用", code, "成功", null);
        return catalogBoard();
    }

    @Override
    @Transactional
    public OpsCatalogBoardView saveCatalog(SaveOpsCatalogCommand command) {
        OpsUser ops = requireOps();
        AppCatalog row = findCatalog(command.getAppCode().trim());
        if (row == null) {
            throw new BusinessException("目录中无此应用");
        }
        if (command.getAppName() != null && !command.getAppName().isBlank()) {
            row.setAppName(command.getAppName().trim());
        }
        if (command.getEntryPath() != null) {
            row.setEntryPath(catalogEntry(row.getAppCode(), command.getEntryPath()));
        }
        if (command.getVersionText() != null) {
            row.setVersionText(trimToNull(command.getVersionText()));
        }
        if (command.getStatusFlag() != null && !command.getStatusFlag().isBlank()) {
            String status = command.getStatusFlag().trim();
            if (KIND_TENANT.equals(row.getAppKind())) {
                if (!Set.of("listed", "gray", "off").contains(status)) {
                    throw new BusinessException("客户自研不走平台发版，只能改可见状态或停用");
                }
            } else if (!CATALOG_STATUS.contains(status)) {
                throw new BusinessException("状态不正确");
            }
            row.setStatusFlag(status);
        }
        stampCatalog(row, ops, false);
        if (appCatalogMapper.updateById(row) != 1) throw new BusinessException("应用目录更新失败");
        auditCatalog(ops, row, "更新应用目录");
        return catalogBoard();
    }

    @Override
    @Transactional
    public OpsCatalogBoardView retireCatalog(RetireOpsCatalogCommand command) {
        OpsUser ops = requireOps();
        String code = command.getAppCode().trim();
        AppCatalog row = appCatalogMapper.lockAny(code);
        if (row == null || "1".equals(row.getDeleted())) {
            throw new BusinessException("目录中无此应用");
        }
        appOpenMapper.delete(new LambdaQueryWrapper<AppOpen>().eq(AppOpen::getAppCode, code));
        userAppGrantMapper.delete(new LambdaQueryWrapper<UserAppGrant>().eq(UserAppGrant::getAppCode, code));
        if (appCatalogMapper.deleteById(row.getId()) != 1) throw new BusinessException("废弃应用失败");
        auditCatalog(ops, row, "废弃应用");
        return catalogBoard();
    }

    private void auditCatalog(OpsUser ops, AppCatalog row, String action) {
        String tenantId = KIND_TENANT.equals(row.getAppKind()) ? row.getTsEnterId() : null;
        EnterRecord tenant = tenantId == null ? null : enterRecordMapper.selectById(tenantId);
        governance.append(ops, tenant == null ? "—" : tenant.getEnterName(), tenantId,
                action, row.getAppCode(), "成功", null);
    }

    @Override
    public List<OpsIconRowView> listIcons() {
        requireOps();
        List<AppOpen> opens = appOpenMapper.selectList(new LambdaQueryWrapper<AppOpen>()
                .orderByAsc(AppOpen::getSortNo)
                .orderByAsc(AppOpen::getAppName));
        Map<String, OpsIconRowView> unique = new LinkedHashMap<>();
        for (AppOpen open : opens) {
            if (!implanted(open) || open.getAppCode() == null || open.getAppCode().isBlank()) {
                continue;
            }
            unique.computeIfAbsent(open.getAppCode(), code -> {
                OpsIconRowView row = new OpsIconRowView();
                row.setAppCode(code);
                row.setAppName(open.getAppName());
                return row;
            });
        }
        return new ArrayList<>(unique.values());
    }

    @Override
    public List<OpsChangeRowView> listChanges() {
        requireOps();
        List<EnterRecord> enters = enterRecordMapper.selectList(new LambdaQueryWrapper<EnterRecord>());
        List<OpsChangeRowView> rows = new ArrayList<>();
        for (EnterRecord enter : enters) {
            if (hasPending(enter.getBizCertStatus(), enter.getBizRemark())) {
                rows.add(changeRow(enter, "工商登记变更", enter.getBizRemark()));
            }
            if (hasPending(enter.getBankCertStatus(), enter.getBankRemark())) {
                rows.add(changeRow(enter, "银行账户变更", enter.getBankRemark()));
            }
        }
        return rows;
    }

    private List<OpsAppRowView> appsOf(String enterId) {
        if (enterId == null || enterId.isBlank()) {
            throw new BusinessException("请选择企业");
        }
        List<AppOpen> opens = appOpenMapper.selectList(new LambdaQueryWrapper<AppOpen>()
                .eq(AppOpen::getTsEnterId, enterId)
                .orderByAsc(AppOpen::getSortNo)
                .orderByAsc(AppOpen::getAppName));
        List<OpsAppRowView> rows = new ArrayList<>();
        for (AppOpen open : opens) {
            if (!implanted(open)) {
                continue;
            }
            ExtTargetSupport.Probe probe = ExtTargetSupport.probe(open.getTargetUrl(), targetPolicy, localForward(open));
            OpsAppRowView row = new OpsAppRowView();
            row.setAppCode(open.getAppCode());
            row.setAppName(open.getAppName());
            row.setHideFlag(open.getHideFlag() == null ? "0" : open.getHideFlag());
            row.setEntryPath(open.getEntryPath());
            row.setTargetUrl(open.getTargetUrl());
            row.setHealth(probe.health());
            row.setHealthHint(probe.hint());
            rows.add(row);
        }
        return rows;
    }

    private boolean implanted(AppOpen open) {
        return open.getEntryPath() != null && !open.getEntryPath().isBlank();
    }

    private int nextSort(String enterId) {
        List<AppOpen> opens = appOpenMapper.selectList(new LambdaQueryWrapper<AppOpen>()
                .eq(AppOpen::getTsEnterId, enterId));
        int max = 0;
        for (AppOpen open : opens) {
            if (open.getSortNo() != null && open.getSortNo() > max) {
                max = open.getSortNo();
            }
        }
        return max + 10;
    }

    private String catalogEntry(String code, String path) {
        if (path == null || path.isEmpty()) return "/workbench/ext/" + code;
        if (path.length() > 200 || !path.matches("/workbench/(ext|app)/[A-Za-z0-9_-]+(/[A-Za-z0-9_-]+)*")
                || !path.split("/")[3].equals(code)) {
            throw new BusinessException("入口须为 /workbench/ext/全局应用码 或 /workbench/app/全局应用码，可追加安全子路径");
        }
        return path;
    }

    private void checkTarget(String appCode, String target) {
        // 老模块有独立启动协议（包括延伟的 ?entry= 和本地转发）。通用地址不继承该例外。
        if (!com.gooci.console.common.YanweiApps.member(appCode)
                && !com.gooci.console.common.AiFamily.member(appCode) && !"AI_ZHIGU".equals(appCode)) {
            java.net.URI uri;
            try {
                uri = java.net.URI.create(target);
            } catch (IllegalArgumentException ex) {
                throw new BusinessException("服务地址格式无效");
            }
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getRawAuthority().endsWith(":") || uri.getHost().endsWith(".")
                    || uri.getPort() == 0 || uri.getPort() > 65535 || target.length() > 300
                    || !uri.getRawPath().matches("(/[A-Za-z0-9_-]+)*/?")
                    || !targetPolicy.allowHosts().contains(uri.getHost().toLowerCase(Locale.ROOT))
                    || Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost().toLowerCase(Locale.ROOT))) {
                throw new BusinessException("请填写允许名单内的公网 HTTPS 地址，不含凭据、参数或片段");
            }
            String reason = ExtTargetSupport.denyReason(target,
                    ExtTargetSupport.policy(String.join(",", targetPolicy.allowHosts()), true));
            if (reason != null) throw new BusinessException(reason);
            return;
        }
        String deny = ExtTargetSupport.denyReason(target, targetPolicy, localForwardCode(appCode));
        if (deny != null) throw new BusinessException(deny);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.jdbc.core.JdbcTemplate db;

    private EnterRecord actionScope(String enterId, String code, boolean lock) {
        if (enterId == null || !enterId.matches("[A-Za-z0-9_-]{1,36}")
                || code == null || !code.matches("[A-Za-z0-9_-]{2,50}")) {
            throw new BusinessException("请选择有效租户及应用");
        }
        EnterRecord enter = requireEnter(enterId);
        AppCatalog app = lock ? appCatalogMapper.lockAny(code) : findCatalog(code);
        if (app == null || "1".equals(app.getDeleted()) || !(KIND_CORE.equals(app.getAppKind())
                || (KIND_TENANT.equals(app.getAppKind()) && enterId.equals(app.getTsEnterId())))) {
            throw new BusinessException("应用不存在或不属于该企业");
        }
        return enter;
    }

    @Override
    public List<AiAction> listActions(String enterId, String appCode) {
        requireOps();
        actionScope(enterId, appCode, false);
        return actionRows(enterId, appCode);
    }

    private List<AiAction> actionRows(String enterId, String appCode) {
        return db.query("""
                SELECT action_code,http_method,relative_path,permission,action_type,enabled,revision
                FROM gooci_console.tm_app_ai_action WHERE ts_enter_id=? AND app_code=? ORDER BY action_code
                """, (r, n) -> new AiAction(enterId, appCode, r.getString(1), r.getString(2), r.getString(3),
                        r.getString(4), r.getString(5), r.getBoolean(6), r.getInt(7)), enterId, appCode);
    }

    @Override
    @Transactional
    public List<AiAction> saveAction(AiAction cmd) {
        OpsUser ops = requireOps();
        EnterRecord enter = actionScope(cmd.enterId(), cmd.appCode(), true);
        // Retain descriptive registrations for legacy packages. An enabled action must
        // use the same closed path namespace that the deployment contract accepts.
        if (cmd.relativePath() == null || !cmd.relativePath().matches("(/[A-Za-z0-9_-]+)+")
                || (cmd.enabled() && !cmd.relativePath().matches("/api/mod/actions(/[A-Za-z0-9_-]+)+"))) {
            throw new BusinessException("启用动作须使用 /api/mod/actions/ 下的安全相对路径");
        }
        if (cmd.permission() == null || !("ADMIN".equals(cmd.permission())
                || cmd.permission().matches("FUNC:[\\p{L}\\p{N}_（）() -]{1,100}")
                && !cmd.permission().substring(5).isBlank() && cmd.permission().equals(cmd.permission().strip()))) {
            throw new BusinessException("权限须为 ADMIN 或 FUNC:功能角色名");
        }
        if (!("query".equals(cmd.actionType()) && "GET".equals(cmd.httpMethod()))
                && !("propose".equals(cmd.actionType()) && cmd.httpMethod() != null
                && Set.of("POST", "PUT", "PATCH", "DELETE").contains(cmd.httpMethod()))) {
            throw new BusinessException("查询仅允许 GET；写入必须登记为提案");
        }
        if (cmd.permission().startsWith("FUNC:") && cmd.enabled() && db.queryForList("""
                SELECT 1 FROM gooci_console.tm_app_role WHERE ts_enter_id=? AND app_code=?
                  AND role_kind='FUNC' AND role_name=? AND is_delete='0' FOR SHARE
                """, cmd.enterId(), cmd.appCode(), cmd.permission().substring(5)).isEmpty()) {
            throw new BusinessException("该租户应用没有此功能角色");
        }
        int changed;
        if (cmd.revision() == 0) {
            changed = db.update("""
                    INSERT INTO gooci_console.tm_app_ai_action
                        (ts_enter_id,app_code,action_code,http_method,relative_path,permission,action_type,enabled,upd_usr_id)
                    VALUES (?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                    """, cmd.enterId(), cmd.appCode(), cmd.actionCode(), cmd.httpMethod(), cmd.relativePath(),
                    cmd.permission(), cmd.actionType(), cmd.enabled(), ops.getId());
        } else {
            changed = db.update("""
                    UPDATE gooci_console.tm_app_ai_action SET http_method=?,relative_path=?,permission=?,action_type=?,
                        enabled=?,revision=revision+1,upd_usr_id=?,upd_time=clock_timestamp()
                    WHERE ts_enter_id=? AND app_code=? AND action_code=? AND revision=?
                    """, cmd.httpMethod(), cmd.relativePath(), cmd.permission(), cmd.actionType(), cmd.enabled(),
                    ops.getId(), cmd.enterId(), cmd.appCode(), cmd.actionCode(), cmd.revision());
        }
        if (changed != 1) throw new BusinessException("动作编号已存在或记录已变化，请重新加载");
        governance.append(ops, enter.getEnterName(), enter.getId(), cmd.revision() == 0 ? "登记 AI 接口"
                : cmd.enabled() ? "更新 AI 接口" : "停用 AI 接口", cmd.appCode() + ":" + cmd.actionCode(), "成功", null);
        return actionRows(cmd.enterId(), cmd.appCode());
    }

    private boolean localForward(AppOpen open) {
        return true;
    }

    private boolean localForwardCode(String appCode) {
        return true;
    }

    private boolean hasPending(String status, String remark) {
        if ("0".equals(status)) {
            return true;
        }
        return remark != null && !remark.isBlank();
    }

    private OpsChangeRowView changeRow(EnterRecord enter, String kind, String remark) {
        OpsChangeRowView row = new OpsChangeRowView();
        row.setEnterId(enter.getId());
        row.setEnterName(enter.getEnterName());
        row.setKind(kind);
        row.setRemark(remark == null ? "" : remark);
        return row;
    }

    private OpsSiteView siteView() {
        SysParameter parameter = sysParameterMapper.selectOne(new LambdaQueryWrapper<SysParameter>()
                .eq(SysParameter::getParamCode, "SERVICE_PHONE"));
        OpsSiteView view = new OpsSiteView();
        view.setBrandName("GOOCI 谷器");
        view.setServicePhone(parameter == null || parameter.getParamValue() == null ? "" : parameter.getParamValue());
        return view;
    }

    private OpsSessionView toSession(OpsUser user, String token) {
        OpsSessionView view = new OpsSessionView();
        view.setToken(token);
        view.setUserId(user.getId());
        view.setDisplayName(user.getDisplayName());
        view.setScope("ops");
        return view;
    }

    private Map<String, LocalDateTime> lastLogins() {
        Map<String, LocalDateTime> last = new LinkedHashMap<>();
        List<SysUser> users = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>());
        for (SysUser user : users) {
            if (user.getTsEnterId() == null || user.getLastLoginTime() == null) {
                continue;
            }
            LocalDateTime current = last.get(user.getTsEnterId());
            if (current == null || user.getLastLoginTime().isAfter(current)) {
                last.put(user.getTsEnterId(), user.getLastLoginTime());
            }
        }
        return last;
    }

    private OpsEnterRowView enterRow(EnterRecord enter) {
        List<AppOpen> opens = appOpenMapper.selectList(new LambdaQueryWrapper<AppOpen>()
                .eq(AppOpen::getTsEnterId, enter.getId()));
        int[] pair = new int[2];
        List<String> names = new ArrayList<>();
        for (AppOpen open : opens) {
            if (!implanted(open)) {
                continue;
            }
            pair[0]++;
            if (!"1".equals(open.getHideFlag())) {
                pair[1]++;
            }
            String label = open.getAppName() == null || open.getAppName().isBlank()
                    ? open.getAppCode() : open.getAppName();
            names.add(label);
        }
        return toEnterRow(enter, pair, names, lastLogins().get(enter.getId()));
    }

    private OpsEnterRowView toEnterRow(EnterRecord enter, int[] pair, List<String> names, LocalDateTime lastLogin) {
        OpsEnterRowView row = new OpsEnterRowView();
        row.setId(enter.getId());
        row.setEnterCode(enter.getEnterCode());
        row.setEnterName(enter.getEnterName());
        row.setCertStatus(enter.getCertStatus());
        row.setRegionText(enter.getRegionText());
        row.setIndustryName(enter.getIndustryName());
        row.setAppCount(pair[0]);
        row.setVisibleAppCount(pair[1]);
        row.setAppNames(names);
        row.setExpireDate(enter.getExpireDate());
        row.setSeatUsed(enter.getSeatUsed());
        row.setSeatLimit(enter.getSeatLimit());
        row.setStorageUsedGb(enter.getStorageUsedGb());
        row.setStorageLimitGb(enter.getStorageLimitGb());
        row.setSettleMode(enter.getSettleMode());
        row.setSalesOwner(enter.getSalesOwner());
        row.setLastLoginTime(lastLogin);
        row.setHoldFlag(enter.getHoldFlag() == null ? "0" : enter.getHoldFlag());
        row.setHoldReason(enter.getHoldReason());
        row.setHoldUntil(enter.getHoldUntil());
        return row;
    }

    private EnterRecord requireEnter(String enterId) {
        EnterRecord enter = enterRecordMapper.selectById(enterId);
        if (enter == null) {
            throw new BusinessException("租户不存在");
        }
        return enter;
    }

    private String nextEnterCode(String requested) {
        String code = trimToNull(requested);
        if (code == null) {
            return "E" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        }
        if (!code.matches("[A-Za-z0-9_-]{4,20}")) {
            throw new BusinessException("租户编码 4–20 位，仅字母数字下划线或短横线");
        }
        Long exist = enterRecordMapper.selectCount(new LambdaQueryWrapper<EnterRecord>()
                .eq(EnterRecord::getEnterCode, code));
        if (exist != null && exist > 0) {
            throw new BusinessException("租户编码已存在");
        }
        return code;
    }

    private String parseDate(String value, String label) {
        String text = trimToNull(value);
        if (text == null) {
            return null;
        }
        try {
            return LocalDate.parse(text).toString();
        } catch (DateTimeParseException ex) {
            throw new BusinessException(label + "格式为 YYYY-MM-DD");
        }
    }

    private String regionText(EnterRecord enter) {
        List<String> parts = new ArrayList<>();
        if (trimToNull(enter.getProvinceName()) != null) {
            parts.add(enter.getProvinceName().trim());
        }
        if (trimToNull(enter.getCityName()) != null) {
            parts.add(enter.getCityName().trim());
        }
        if (trimToNull(enter.getDistrictName()) != null) {
            parts.add(enter.getDistrictName().trim());
        }
        return parts.isEmpty() ? null : String.join("", parts);
    }

    private void stamp(EnterRecord enter, OpsUser ops) {
        enter.setUpdUsrId(ops.getId());
        enter.setUpdUsrName(ops.getDisplayName());
        enter.setUpdTime(LocalDateTime.now());
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        return text.isEmpty() ? null : text;
    }

    private void syncCatalogFromOpens() {
        Set<String> codes = new HashSet<>();
        for (AppCatalog exist : appCatalogMapper.selectList(null)) {
            if (exist.getAppCode() != null) {
                codes.add(exist.getAppCode());
            }
        }
        for (AppOpen open : appOpenMapper.selectList(null)) {
            if (!implanted(open) || open.getAppCode() == null || open.getAppCode().isBlank()) {
                continue;
            }
            boolean fromHub = "AI中台".equals(open.getCrtUsrName());
            if (codes.contains(open.getAppCode())) {
                if (fromHub) {
                    markCatalogTenant(open);
                }
                continue;
            }
            AppCatalog retired = appCatalogMapper.findAny(open.getAppCode());
            if (retired != null) {
                continue;
            }
            AppCatalog row = new AppCatalog();
            row.setId(UUID.randomUUID().toString());
            row.setAppCode(open.getAppCode());
            row.setShortCode(open.getAppCode());
            row.setAppName(open.getAppName());
            row.setAppKind(fromHub ? KIND_TENANT : KIND_CORE);
            row.setStatusFlag("listed");
            row.setCrtUsrId(open.getCrtUsrId());
            row.setCrtUsrName(open.getCrtUsrName());
            row.setCrtTime(open.getCrtTime() == null ? LocalDateTime.now() : open.getCrtTime());
            row.setUpdTime(row.getCrtTime());
            if (fromHub) {
                row.setTsEnterId(open.getTsEnterId());
            }
            try {
                appCatalogMapper.insert(row);
                codes.add(open.getAppCode());
            } catch (DuplicateKeyException ignored) {
                // 已废弃软删行仍占应用码，不能写回目录
            }
        }
    }

    private OpsCatalogBoardView catalogBoard() {
        Map<String, EnterRecord> enters = new HashMap<>();
        for (EnterRecord enter : enterRecordMapper.selectList(null)) {
            enters.put(enter.getId(), enter);
        }
        Map<String, Integer> openCount = new HashMap<>();
        Set<String> cover = new HashSet<>();
        for (AppOpen open : appOpenMapper.selectList(null)) {
            if (!implanted(open) || open.getAppCode() == null) {
                continue;
            }
            openCount.merge(open.getAppCode(), 1, Integer::sum);
            if (open.getTsEnterId() != null) {
                cover.add(open.getTsEnterId());
            }
        }
        Map<String, Set<String>> perms = new HashMap<>();
        for (AppRole role : appRoleMapper.selectList(null)) {
            if (role.getAppCode() == null || role.getAppCode().isBlank()) {
                continue;
            }
            String key = role.getRoleKind() + ":" + role.getRoleName();
            perms.computeIfAbsent(role.getAppCode(), code -> new HashSet<>()).add(key);
        }
        List<SysMenu> menus = sysMenuMapper.selectList(null);
        List<AppCatalog> catalogs = appCatalogMapper.selectList(new LambdaQueryWrapper<AppCatalog>()
                .orderByAsc(AppCatalog::getAppKind)
                .orderByAsc(AppCatalog::getShortCode));
        Map<String, Integer> actionCounts = new HashMap<>();
        db.query("""
                SELECT app_code, count(*) FROM gooci_console.tm_app_ai_action
                GROUP BY app_code
                """, rs -> { actionCounts.put(rs.getString(1), rs.getInt(2)); });
        OpsCatalogBoardView board = new OpsCatalogBoardView();
        for (AppCatalog cat : catalogs) {
            OpsCatalogRowView row = new OpsCatalogRowView();
            row.setAppCode(cat.getAppCode());
            row.setShortCode(cat.getShortCode() == null || cat.getShortCode().isBlank() ? cat.getAppCode() : cat.getShortCode());
            row.setAppName(cat.getAppName());
            row.setAppKind(KIND_TENANT.equals(cat.getAppKind()) ? KIND_TENANT : KIND_CORE);
            row.setVersionText(cat.getVersionText());
            row.setEntryPath(cat.getEntryPath());
            row.setStatusFlag(cat.getStatusFlag());
            row.setOwnerEnterId(cat.getTsEnterId());
            if (cat.getTsEnterId() != null) {
                EnterRecord owner = enters.get(cat.getTsEnterId());
                if (owner != null) row.setOwnerEnterName(owner.getEnterName());
            }
            row.setOpenEnterCount(openCount.getOrDefault(cat.getAppCode(), 0));
            row.setResourceText(resourceText(cat, perms, menus, actionCounts.getOrDefault(cat.getAppCode(), 0)));
            row.setRegisteredDate(dateOnly(cat.getCrtTime()));
            board.getRows().add(row);
        }
        board.setCoverEnterCount(cover.size());
        return board;
    }

    private void ensureCoreCatalog(AppOpen open, OpsUser ops) {
        if (open == null || open.getAppCode() == null || open.getAppCode().isBlank()) {
            return;
        }
        AppCatalog any = appCatalogMapper.findAny(open.getAppCode());
        if (any != null) {
            return;
        }
        AppCatalog row = new AppCatalog();
        row.setId(UUID.randomUUID().toString());
        row.setAppCode(open.getAppCode());
        row.setShortCode(open.getAppCode());
        row.setAppName(open.getAppName());
        row.setAppKind(KIND_CORE);
        row.setStatusFlag("listed");
        stampCatalog(row, ops, true);
        try {
            appCatalogMapper.insert(row);
        } catch (DuplicateKeyException ignored) {
            // 已废弃软删行仍占应用码
        }
    }

    private void markCatalogTenant(AppOpen open) {
        AppCatalog row = findCatalog(open.getAppCode());
        if (row == null) {
            return;
        }
        boolean dirty = false;
        if (!KIND_TENANT.equals(row.getAppKind())) {
            row.setAppKind(KIND_TENANT);
            dirty = true;
        }
        if (open.getTsEnterId() != null && !open.getTsEnterId().equals(row.getTsEnterId())) {
            row.setTsEnterId(open.getTsEnterId());
            dirty = true;
        }
        if (dirty) {
            appCatalogMapper.updateById(row);
        }
    }

    private String resourceText(AppCatalog cat, Map<String, Set<String>> perms, List<SysMenu> menus, int actionCount) {
        Set<String> perm = new HashSet<>();
        if (cat.getAppCode() != null && perms.get(cat.getAppCode()) != null) {
            perm.addAll(perms.get(cat.getAppCode()));
        }
        if (cat.getShortCode() != null && perms.get(cat.getShortCode()) != null) {
            perm.addAll(perms.get(cat.getShortCode()));
        }
        int menu = 0;
        for (SysMenu item : menus) {
            if (menuOf(item, cat.getAppCode()) || menuOf(item, cat.getShortCode())) {
                menu++;
            }
        }
        if (menu == 0 && perm.isEmpty() && actionCount == 0) {
            return "—";
        }
        return "菜单 " + menu + " / 权限点 " + perm.size() + " / AI 接口 " + actionCount;
    }

    private boolean menuOf(SysMenu menu, String code) {
        if (code == null || code.isBlank()) {
            return false;
        }
        if (code.equals(menu.getMenuCode())) {
            return true;
        }
        String path = menu.getRoutePath();
        if (path == null || path.isBlank()) {
            return false;
        }
        return path.equals("/workbench/app/" + code)
                || path.equals("/workbench/ext/" + code)
                || path.startsWith("/workbench/app/" + code + "/")
                || path.startsWith("/workbench/ext/" + code + "/");
    }

    private AppCatalog findCatalog(String appCode) {
        return appCatalogMapper.selectOne(new LambdaQueryWrapper<AppCatalog>()
                .eq(AppCatalog::getAppCode, appCode));
    }

    private void rejectRetiredCode(String appCode) {
        AppCatalog any = appCatalogMapper.findAny(appCode);
        if (any != null && "1".equals(any.getDeleted())) {
            throw new BusinessException("该应用已废弃，不能用同一应用码再建");
        }
    }

    private String requireAppCode(String raw) {
        String code = raw == null ? "" : raw.trim();
        if (!code.matches("[A-Za-z0-9_]{2,40}")) {
            throw new BusinessException("应用码只允许字母数字下划线，2到40位");
        }
        return code;
    }

    private void stampCatalog(AppCatalog row, OpsUser ops, boolean create) {
        LocalDateTime now = LocalDateTime.now();
        if (create) {
            row.setCrtUsrId(ops.getId());
            row.setCrtUsrName(ops.getDisplayName());
            row.setCrtTime(now);
        }
        row.setUpdUsrId(ops.getId());
        row.setUpdUsrName(ops.getDisplayName());
        row.setUpdTime(now);
    }

    private String dateOnly(LocalDateTime time) {
        if (time == null) {
            return null;
        }
        return time.toLocalDate().toString();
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
}
