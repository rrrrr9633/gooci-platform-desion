package com.yanwei.qc.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName GenerateReq
 * @Description 按区间生成实测值。scope=all|col|row
 */
@Getter
@Setter
public class GenerateReq {
    private String scope;
    private Integer col;
    private Long itemId;
}
