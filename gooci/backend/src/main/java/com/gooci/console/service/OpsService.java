package com.gooci.console.service;

import com.gooci.console.web.dto.CreateOpsCoreAppCommand;
import com.gooci.console.web.dto.CreateOpsEnterCommand;
import com.gooci.console.web.dto.HoldOpsEnterCommand;
import com.gooci.console.web.dto.ImplantOpsAppCommand;
import com.gooci.console.web.dto.LoginCommand;
import com.gooci.console.web.dto.OpsAppRowView;
import com.gooci.console.web.dto.OpsCatalogBoardView;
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

import java.util.List;

/**
 * @ClassName OpsService
 * @Description 厂商运营台。与企业工作台账号隔离
 * @author GooCi
 * @date 2026-03-26
 */
public interface OpsService {

    OpsSessionView login(LoginCommand command);

    OpsSessionView session();

    OpsSiteView loadSite();

    OpsSiteView saveSite(SaveOpsSiteCommand command);

    List<OpsEnterRowView> listEnters();

    OpsEnterRowView createEnter(CreateOpsEnterCommand command);

    OpsEnterRowView holdEnter(HoldOpsEnterCommand command);

    OpsEnterRowView unholdEnter(UnholdOpsEnterCommand command);

    void retireEnter(RetireOpsEnterCommand command);

    List<OpsAppRowView> listApps(String enterId);

    List<OpsAppRowView> saveApp(SaveOpsAppCommand command);

    List<OpsAppRowView> implant(ImplantOpsAppCommand command);

    List<OpsAppRowView> removeApp(RemoveOpsAppCommand command);

    OpsCatalogBoardView listCatalog();

    /** 登记项不是可执行操作；revision=0 新增，非零仅更新同一租户和应用内的原动作。 */
    record AiAction(
            @jakarta.validation.constraints.NotBlank String enterId,
            @jakarta.validation.constraints.NotBlank String appCode,
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 64)
            @jakarta.validation.constraints.Pattern(regexp = "[A-Za-z][A-Za-z0-9_-]*(\\.[A-Za-z0-9_-]+)*", message = "动作编号格式错误") String actionCode,
            @jakarta.validation.constraints.NotBlank String httpMethod,
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 200)
            @jakarta.validation.constraints.Pattern(regexp = "(/[A-Za-z0-9_-]+)+", message = "路径须以单个 / 开头，只能包含字母、数字、下划线、短横线及路径分隔符") String relativePath,
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Pattern(regexp = "ADMIN|FUNC:[\\p{L}\\p{N}_（）() -]{1,100}", message = "请填写 ADMIN 或 FUNC:功能角色名") String permission,
            @jakarta.validation.constraints.NotBlank String actionType,
            @jakarta.validation.constraints.NotNull Boolean enabled,
            @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Min(0) Integer revision) {}

    List<AiAction> listActions(String enterId, String appCode);

    List<AiAction> saveAction(AiAction command);

    OpsCatalogBoardView createCoreApp(CreateOpsCoreAppCommand command);

    OpsCatalogBoardView registerTenantApp(RegisterOpsTenantAppCommand command);

    OpsCatalogBoardView saveCatalog(SaveOpsCatalogCommand command);

    OpsCatalogBoardView retireCatalog(RetireOpsCatalogCommand command);

    List<OpsIconRowView> listIcons();

    List<OpsChangeRowView> listChanges();
}
