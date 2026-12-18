package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.Map;

/**
 * @ClassName FillSpecView
 * @Description 一张模板下的一档规格
 */
@Getter
@Setter
public class FillSpecView {
    private Long id;
    private String spec;
    private Integer qty;
    private Map<String, String> values;
    private Integer sortNo;
}
