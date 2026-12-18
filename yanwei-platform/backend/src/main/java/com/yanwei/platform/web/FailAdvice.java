package com.yanwei.platform.web;

import com.yanwei.platform.common.ApiResult;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * @ClassName FailAdvice
 * @Description 业务参数错误转失败返回
 */
@RestControllerAdvice
public class FailAdvice {

    @ExceptionHandler(IllegalArgumentException.class)
    public ApiResult<Void> fail(IllegalArgumentException ex) {
        return ApiResult.fail(ex.getMessage());
    }
}
