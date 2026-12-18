package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName FillAnchorView
 * @Description 字母在原图上的位置。nx/ny 为图纸宽高百分比；h 填右侧，v 填上侧
 */
@Getter
@Setter
public class FillAnchorView {
    private String code;
    private Double nx;
    private Double ny;
    private String axis;
    private String source;
}
