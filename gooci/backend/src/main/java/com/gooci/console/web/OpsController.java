package com.gooci.console.web;

import com.gooci.console.common.ApiResult;
import com.gooci.console.service.OpsService;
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
import com.gooci.console.service.CustomRequestService;
import com.gooci.console.service.OpsGovernanceService;
import com.gooci.console.web.dto.BackflowOpsRequestCommand;
import com.gooci.console.web.dto.OpsAuditBoardView;
import com.gooci.console.web.dto.OpsAuditExportView;
import com.gooci.console.web.dto.OpsAuditVerifyView;
import com.gooci.console.web.dto.OpsRequestBoardView;
import com.gooci.console.web.dto.OpsSettingBoardView;
import com.gooci.console.web.dto.RestoreOpsSettingsCommand;
import com.gooci.console.web.dto.SaveOpsSettingCommand;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * @ClassName OpsController
 * @Description 厂商运营台接口。不进企业工作台
 * @author GooCi
 * @date 2026-03-26
 */
@RestController
@RequestMapping("/api/ops")
public class OpsController {

    private final OpsService opsService;
    private final CustomRequestService customRequestService;
    private final OpsGovernanceService opsGovernanceService;

    public OpsController(
            OpsService opsService,
            CustomRequestService customRequestService,
            OpsGovernanceService opsGovernanceService) {
        this.opsService = opsService;
        this.customRequestService = customRequestService;
        this.opsGovernanceService = opsGovernanceService;
    }

    @PostMapping("/auth/login")
    public ApiResult<OpsSessionView> login(@Valid @RequestBody LoginCommand command) {
        return ApiResult.ok(opsService.login(command));
    }

    @GetMapping("/session")
    public ApiResult<OpsSessionView> session() {
        return ApiResult.ok(opsService.session());
    }

    @GetMapping("/site")
    public ApiResult<OpsSiteView> site() {
        return ApiResult.ok(opsService.loadSite());
    }

    @PostMapping("/site")
    public ApiResult<OpsSiteView> saveSite(@Valid @RequestBody SaveOpsSiteCommand command) {
        return ApiResult.ok(opsService.saveSite(command));
    }

    @GetMapping("/enters")
    public ApiResult<List<OpsEnterRowView>> enters() {
        return ApiResult.ok(opsService.listEnters());
    }

    @PostMapping("/enters")
    public ApiResult<OpsEnterRowView> createEnter(@Valid @RequestBody CreateOpsEnterCommand command) {
        return ApiResult.ok(opsService.createEnter(command));
    }

    @PostMapping("/enters/hold")
    public ApiResult<OpsEnterRowView> holdEnter(@Valid @RequestBody HoldOpsEnterCommand command) {
        return ApiResult.ok(opsService.holdEnter(command));
    }

    @PostMapping("/enters/unhold")
    public ApiResult<OpsEnterRowView> unholdEnter(@Valid @RequestBody UnholdOpsEnterCommand command) {
        return ApiResult.ok(opsService.unholdEnter(command));
    }

    @PostMapping("/enters/retire")
    public ApiResult<Void> retireEnter(@Valid @RequestBody RetireOpsEnterCommand command) {
        opsService.retireEnter(command);
        return ApiResult.ok(null);
    }

    @GetMapping("/apps")
    public ApiResult<List<OpsAppRowView>> apps(@RequestParam String enterId) {
        return ApiResult.ok(opsService.listApps(enterId));
    }

    @PostMapping("/apps")
    public ApiResult<List<OpsAppRowView>> saveApp(@Valid @RequestBody SaveOpsAppCommand command) {
        return ApiResult.ok(opsService.saveApp(command));
    }

    @PostMapping("/apps/implant")
    public ApiResult<List<OpsAppRowView>> implant(@Valid @RequestBody ImplantOpsAppCommand command) {
        return ApiResult.ok(opsService.implant(command));
    }

    @PostMapping("/apps/remove")
    public ApiResult<List<OpsAppRowView>> removeApp(@Valid @RequestBody RemoveOpsAppCommand command) {
        return ApiResult.ok(opsService.removeApp(command));
    }

    @GetMapping("/catalog")
    public ApiResult<OpsCatalogBoardView> catalog() {
        return ApiResult.ok(opsService.listCatalog());
    }

    @PostMapping("/catalog/core")
    public ApiResult<OpsCatalogBoardView> createCore(@Valid @RequestBody CreateOpsCoreAppCommand command) {
        return ApiResult.ok(opsService.createCoreApp(command));
    }

    @PostMapping("/catalog/tenant")
    public ApiResult<OpsCatalogBoardView> registerTenant(@Valid @RequestBody RegisterOpsTenantAppCommand command) {
        return ApiResult.ok(opsService.registerTenantApp(command));
    }

    @PostMapping("/catalog")
    public ApiResult<OpsCatalogBoardView> saveCatalog(@Valid @RequestBody SaveOpsCatalogCommand command) {
        return ApiResult.ok(opsService.saveCatalog(command));
    }

    @GetMapping("/catalog/actions")
    public ApiResult<List<OpsService.AiAction>> actions(@RequestParam String enterId, @RequestParam String appCode) {
        return ApiResult.ok(opsService.listActions(enterId, appCode));
    }

    @PostMapping("/catalog/actions")
    public ApiResult<List<OpsService.AiAction>> saveAction(@Valid @RequestBody OpsService.AiAction command) {
        return ApiResult.ok(opsService.saveAction(command));
    }

    @PostMapping("/catalog/retire")
    public ApiResult<OpsCatalogBoardView> retireCatalog(@Valid @RequestBody RetireOpsCatalogCommand command) {
        return ApiResult.ok(opsService.retireCatalog(command));
    }

    @GetMapping("/icons")
    public ApiResult<List<OpsIconRowView>> icons() {
        return ApiResult.ok(opsService.listIcons());
    }

    @GetMapping("/changes")
    public ApiResult<List<OpsChangeRowView>> changes() {
        return ApiResult.ok(opsService.listChanges());
    }

    @GetMapping("/requests")
    public ApiResult<OpsRequestBoardView> requests() {
        return ApiResult.ok(customRequestService.listOps());
    }

    @PostMapping("/requests/backflow")
    public ApiResult<OpsRequestBoardView> backflow(@Valid @RequestBody BackflowOpsRequestCommand command) {
        return ApiResult.ok(customRequestService.convertToBackflow(command));
    }

    @GetMapping("/audit")
    public ApiResult<OpsAuditBoardView> audit(@RequestParam(required = false) Integer hours) {
        return ApiResult.ok(opsGovernanceService.listAudit(hours));
    }

    @GetMapping("/audit/export")
    public ApiResult<OpsAuditExportView> exportAudit(@RequestParam(required = false) Integer hours) {
        return ApiResult.ok(opsGovernanceService.exportAudit(hours));
    }

    @PostMapping("/audit/verify")
    public ApiResult<OpsAuditVerifyView> verifyAudit() {
        return ApiResult.ok(opsGovernanceService.verifyAudit());
    }

    @GetMapping("/settings")
    public ApiResult<OpsSettingBoardView> settings() {
        return ApiResult.ok(opsGovernanceService.listSettings());
    }

    @PostMapping("/settings")
    public ApiResult<OpsSettingBoardView> saveSetting(@Valid @RequestBody SaveOpsSettingCommand command) {
        return ApiResult.ok(opsGovernanceService.saveSetting(command));
    }

    @PostMapping("/settings/restore")
    public ApiResult<OpsSettingBoardView> restoreSettings(@Valid @RequestBody RestoreOpsSettingsCommand command) {
        return ApiResult.ok(opsGovernanceService.restoreSettings(command));
    }
}
