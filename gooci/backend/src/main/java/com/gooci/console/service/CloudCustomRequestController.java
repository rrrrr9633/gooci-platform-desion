package com.gooci.console.service;

import com.gooci.console.common.ApiResult;
import com.gooci.console.security.LoginUserHolder;
import com.gooci.console.web.dto.CreateCustomRequestCommand;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 仅供已登记的中台部署使用，不接受工作台用户或运营人员代提。 */
@RestController
public class CloudCustomRequestController {
    private final CloudLaunchService launches;
    private final CustomRequestService requests;
    private final JdbcTemplate jdbc;

    public CloudCustomRequestController(CloudLaunchService launches, CustomRequestService requests, JdbcTemplate jdbc) {
        this.launches = launches;
        this.requests = requests;
        this.jdbc = jdbc;
    }

    public record Submission(@NotBlank @Size(max = 36) String deploymentId,
                             @NotBlank @Size(max = 128) String userId,
                             @NotBlank @Size(max = 200) String content) {}

    @Transactional
    @PostMapping("/api/cloud-launch/custom-requests")
    public ResponseEntity<ApiResult<Boolean>> submit(@Valid @RequestBody Submission submission,
            @RequestHeader(name = "X-Gooci-Deployment-Credential", required = false) String credential) {
        if (LoginUserHolder.getUserId() != null || !"enter".equals(LoginUserHolder.getScope())
                || credential == null || credential.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        String user = submission.userId();
        String enterprise = launches.publicationEnterprise(submission.deploymentId(), credential, user);
        // 固定当前员工的企业归属，直到原需求池服务完成写入。
        var employees = jdbc.queryForList("""
                SELECT ID FROM TM_SYS_USER WHERE ID = ? AND TS_ENTER_ID = ? AND IS_DELETE = '0' FOR UPDATE
                """, String.class, user, enterprise);
        if (!employees.equals(java.util.List.of(user))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var command = new CreateCustomRequestCommand();
        command.setContent(submission.content());
        try {
            LoginUserHolder.setUserId(user);
            requests.submit(command);
        } finally {
            LoginUserHolder.clear();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(true));
    }
}
