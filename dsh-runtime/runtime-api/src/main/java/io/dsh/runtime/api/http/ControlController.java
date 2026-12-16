package io.dsh.runtime.api.http;

import io.dsh.runtime.contract.AppRole;
import io.dsh.runtime.contract.AppView;
import io.dsh.runtime.contract.ErrorCode;
import io.dsh.runtime.contract.MemberView;
import io.dsh.runtime.contract.PlatformException;
import io.dsh.runtime.contract.RequestActor;
import io.dsh.runtime.contract.TenantRole;
import io.dsh.runtime.contract.TenantView;
import io.dsh.runtime.control.ControlService;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1")
public class ControlController {
    private final ControlService control;
    public ControlController(ControlService control) { this.control = control; }
    @GetMapping("/me/tenants")
    public List<TenantView> tenants(@AuthenticationPrincipal RequestActor actor) { return control.listTenants(actor); }
    @PostMapping("/tenants") @ResponseStatus(HttpStatus.CREATED)
    public TenantView createTenant(@AuthenticationPrincipal RequestActor actor, @RequestBody CreateInput input) {
        return control.createTenant(actor, input.name(), input.code());
    }
    @GetMapping("/tenants/{tenantId}/members")
    public List<MemberView> members(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId) {
        return control.listMembers(actor, tenantId);
    }
    @PostMapping("/tenants/{tenantId}/members") @ResponseStatus(HttpStatus.CREATED)
    public MemberView addMember(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @RequestBody MemberInput input) {
        require(input.principalId() != null && input.role() != null);
        return control.addMember(actor, tenantId, input.principalId(), input.role());
    }
    @PatchMapping("/tenants/{tenantId}/members/{principalId}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void memberStatus(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId,
            @PathVariable UUID principalId, @RequestBody StatusInput input) {
        require(input.active() != null);
        control.setMemberStatus(actor, tenantId, principalId, input.active());
    }
    @PostMapping("/tenants/{tenantId}/apps") @ResponseStatus(HttpStatus.CREATED)
    public AppView createApp(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @RequestBody CreateInput input) {
        return control.createApp(actor, tenantId, input.name(), input.code());
    }
    @GetMapping("/tenants/{tenantId}/apps")
    public List<AppView> apps(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId) { return control.listApps(actor, tenantId); }
    @GetMapping("/tenants/{tenantId}/apps/{appId}")
    public AppView app(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId) {
        return control.getApp(actor, tenantId, appId);
    }
    @PutMapping("/tenants/{tenantId}/apps/{appId}/grants/{principalId}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void grantApp(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId,
            @PathVariable UUID principalId, @RequestBody AppGrantInput input) {
        require(input.role() != null);
        control.grantApp(actor, tenantId, appId, principalId, input.role());
    }
    @DeleteMapping("/tenants/{tenantId}/apps/{appId}/grants/{principalId}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeApp(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId,
            @PathVariable UUID principalId) { control.revokeAppGrant(actor, tenantId, appId, principalId); }
    private static void require(boolean condition) { if (!condition) throw new PlatformException(ErrorCode.VALIDATION_ERROR, "Required input missing"); }
    /** {@code code}: immutable tenant or application code used in application schema names. */
    public record CreateInput(String name, String code) {}
    public record MemberInput(UUID principalId, TenantRole role) {}
    public record StatusInput(Boolean active) {}
    public record AppGrantInput(AppRole role) {}
}
