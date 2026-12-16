package com.gooci.console.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gooci.console.common.BusinessException;
import com.gooci.console.domain.SysParameter;
import com.gooci.console.mapper.SysParameterMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.util.WebUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/** 只读取当前请求所需的一组参数，不因其他组的旧值异常阻断业务。 */
@Component
public class PlatformPolicies implements WebMvcConfigurer {
    private final SysParameterMapper parameters;
    private final ConcurrentHashMap<String, Failure> failures = new ConcurrentHashMap<>();
    private final Clock clock;

    private record Failure(int count, Instant unlockAt) {}

    @org.springframework.beans.factory.annotation.Autowired
    public PlatformPolicies(SysParameterMapper parameters) {
        this(parameters, Clock.systemUTC());
    }

    PlatformPolicies(SysParameterMapper parameters, Clock clock) {
        this.parameters = parameters;
        this.clock = clock;
    }

    private Map<String, Integer> read(PlatformSetting group) {
        SysParameter row = parameters.selectOne(new LambdaQueryWrapper<SysParameter>()
                .eq(SysParameter::getParamCode, group.key));
        if (row == null) throw new BusinessException(group.key + " 参数不存在");
        return group.decode(row.getParamValue());
    }

    public int webHours() {
        return read(PlatformSetting.SESSION).get("webHours");
    }

    /** 调用方只传入已存在的账号 ID，租户与运营账号使用不同的前缀。 */
    public boolean verifyLogin(String accountId, BooleanSupplier passwordMatches) {
        var policy = read(PlatformSetting.LOGIN);
        Failure failure = failures.compute(accountId, (id, previous) -> {
            Instant now = clock.instant();
            if (previous != null && previous.unlockAt() != null) {
                if (now.isBefore(previous.unlockAt())) throw new BusinessException("账号暂时锁定，请稍后重试");
                previous = null;
            }
            if (passwordMatches.getAsBoolean()) return null;
            int count = previous == null ? 1 : previous.count() + 1;
            Instant unlock = count >= policy.get("maxFailures")
                    ? clock.instant().plus(policy.get("lockMinutes"), ChronoUnit.MINUTES) : null;
            return new Failure(count, unlock);
        });
        if (failure != null && failure.unlockAt() != null) throw new BusinessException("账号暂时锁定，请稍后重试");
        return failure == null;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                var upload = WebUtils.getNativeRequest(request, MultipartHttpServletRequest.class);
                if (upload != null && !upload.getMultiFileMap().isEmpty()) {
                    int limit = read(PlatformSetting.UPLOAD).get("fileMb");
                    for (var files : upload.getMultiFileMap().values()) {
                        for (var file : files) {
                            if (file.getSize() > limit * 1024L * 1024L) {
                                throw new BusinessException("单文件大小不能超过 " + limit + " MB");
                            }
                        }
                    }
                }
                return true;
            }
        });
    }
}
