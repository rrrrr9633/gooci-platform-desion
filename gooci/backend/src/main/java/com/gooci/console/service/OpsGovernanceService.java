package com.gooci.console.service;

import com.gooci.console.domain.OpsUser;
import com.gooci.console.web.dto.OpsAuditBoardView;
import com.gooci.console.web.dto.OpsAuditExportView;
import com.gooci.console.web.dto.OpsAuditVerifyView;
import com.gooci.console.web.dto.OpsSettingBoardView;
import com.gooci.console.web.dto.RestoreOpsSettingsCommand;
import com.gooci.console.web.dto.SaveOpsSettingCommand;

import java.time.LocalDateTime;

/**
 * @ClassName OpsGovernanceService
 * @Description 平台治理：审计日志与平台参数
 * @author GooCi
 * @date 2026-12-13
 */
public interface OpsGovernanceService {

    OpsAuditBoardView listAudit(Integer hours);

    OpsAuditExportView exportAudit(Integer hours);

    OpsAuditVerifyView verifyAudit();

    void append(
            OpsUser actor,
            String enterName,
            String enterId,
            String actionName,
            String targetText,
            String resultText,
            LocalDateTime occurredAt);

    OpsSettingBoardView listSettings();

    OpsSettingBoardView saveSetting(SaveOpsSettingCommand command);

    OpsSettingBoardView restoreSettings(RestoreOpsSettingsCommand command);
}
