package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName FillDocView
 * @Description 填参页可选的图档图纸（含填参版本摘要）
 */
@Getter
@Setter
public class FillDocView {
    private Long id;
    private String dwgNo;
    private String name;
    private String spec;
    private String material;
    private String standard;
    private String customer;
    private String category;
    private String secret;
    private String status;
    /** 未生成 / 草稿 / 待复核 / 已复核 */
    private String fillStatus;
    private Long currentTplId;
    private Integer verNo;
    private Integer verCount;
}
