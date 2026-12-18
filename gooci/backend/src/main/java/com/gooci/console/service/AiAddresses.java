package com.gooci.console.service;

import com.gooci.console.common.ApiResult;
import com.gooci.console.common.BusinessException;
import com.gooci.console.security.LoginUserHolder;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.Objects;

/** OPS selects a registered origin. A setting is never a grant or a deployment registration. */
@RestController
@RequestMapping("/api/ops/enters/{enterId}/ai/origins")
public class AiAddresses {
    private final JdbcTemplate db;
    private final OpsService ops;
    private final CloudLaunchService launches;

    public AiAddresses(JdbcTemplate db, OpsService ops, @Lazy CloudLaunchService launches) {
        this.db = db;
        this.ops = ops;
        this.launches = launches;
    }

    public record Change(String version, String scope, String origin, String previous) {}
    public record State(String version, String platform, String custom, String effective,
                        String registered, String reason, boolean ready) {}
    private record Settings(String platform, String custom) {
        String effective() { return custom == null ? platform : custom; }
    }

    private void authorize(String company) {
        if (!LoginUserHolder.ops()) throw new BusinessException("请使用运营账号登录");
        ops.session();
        if (db.queryForList("SELECT id FROM gooci_console.tm_enter WHERE id=? AND is_delete='0'", String.class, company).isEmpty())
            throw new BusinessException("企业不存在或已注销");
    }

    private Settings settings(String company, String version) {
        return db.queryForObject("""
                SELECT (SELECT public_origin FROM gooci_console.tm_ai_origin_default WHERE version=?),
                       (SELECT public_origin FROM gooci_console.tm_ai_origin_override WHERE version=? AND ts_enter_id=?)
                """, (rs, n) -> new Settings(rs.getString(1), rs.getString(2)), version, version, company);
    }

    public void requireMatch(String company, boolean formal, String trusted) {
        String origin = settings(company, formal ? "ZHIGU" : "CLASSIC").effective();
        // Installations without a platform default retain their existing verified endpoint.
        if (origin != null && !origin.equals(trusted)) throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE, "AI 地址与本企业已认证的部署不匹配，请联系运营人员核对");
    }

    private State state(String company, String version) {
        var saved = settings(company, version);
        String registered = null;
        String reason;
        boolean ready = false;
        try {
            registered = launches.boundOrigin(company, version.equals("ZHIGU"));
            ready = saved.effective() == null || registered.equals(saved.effective());
            reason = ready ? "部署配置匹配，尚需实际登录验证" : "地址与企业部署不符，已阻止跳转";
        } catch (ResponseStatusException ex) {
            reason = ex.getReason() == null ? "部署未就绪" : ex.getReason();
        }
        return new State(version, saved.platform(), saved.custom(),
                saved.effective() == null ? registered : saved.effective(), registered, reason, ready);
    }

    @GetMapping
    public ApiResult<List<State>> list(@PathVariable String enterId) {
        authorize(enterId);
        return ApiResult.ok(List.of(state(enterId, "ZHIGU"), state(enterId, "CLASSIC")));
    }

    @PutMapping
    @Transactional
    public ApiResult<List<State>> save(@PathVariable String enterId, @RequestBody Change change) {
        authorize(enterId);
        String version = change.version();
        boolean platform = "PLATFORM".equals(change.scope());
        if (!("ZHIGU".equals(version) || "CLASSIC".equals(version)) || (!platform && !"ENTERPRISE".equals(change.scope())))
            throw new BusinessException("请选择版本和地址作用范围");
        // Serialize even the first save, when there is no address row to lock yet.
        db.execute("LOCK TABLE gooci_console.tm_ai_origin_default, gooci_console.tm_ai_origin_override IN SHARE ROW EXCLUSIVE MODE");
        var before = settings(enterId, version);
        if (!Objects.equals(change.previous(), platform ? before.platform() : before.custom()))
            throw new BusinessException("地址已被其他运营人员修改，请刷新");
        String url = change.origin() == null ? "" : change.origin().strip();
        if (url.isEmpty() && !platform) {
            db.update("DELETE FROM gooci_console.tm_ai_origin_override WHERE ts_enter_id=? AND version=?", enterId, version);
        } else {
            String registered = launches.boundOrigin(enterId, "ZHIGU".equals(version));
            if (url.isEmpty() || url.length() > 255 || !url.equals(registered))
                throw new BusinessException("请使用对应版本已登记并通过认证的完整服务地址");
            if (platform) {
                db.update("""
                    INSERT INTO gooci_console.tm_ai_origin_default(version,public_origin) VALUES (?,?)
                    ON CONFLICT (version) DO UPDATE SET public_origin=excluded.public_origin
                    """, version, url);
            } else {
                db.update("""
                    INSERT INTO gooci_console.tm_ai_origin_override(ts_enter_id,version,public_origin) VALUES (?,?,?)
                    ON CONFLICT (ts_enter_id,version) DO UPDATE SET public_origin=excluded.public_origin
                    """, enterId, version, url);
            }
        }
        return list(enterId);
    }
}
