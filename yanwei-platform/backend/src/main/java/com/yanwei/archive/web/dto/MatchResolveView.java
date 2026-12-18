package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * @ClassName MatchResolveView
 * @Description 图号+材质试算结果
 */
@Getter
@Setter
public class MatchResolveView {
    private String dwg;
    private String material;
    /** 自动 / 需点选 / 手动 / 未命中 */
    private String status;
    private String hint;
    private MatchHitView picked;
    private List<MatchHitView> hits;
}
