package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName PrintItemView
 * @Description 打印清单行
 */
@Getter
@Setter
public class PrintItemView {
    private Long id;
    private Long docId;
    private String dwgNo;
    private String name;
    private String version;
    private String previewTitle;
    private Integer copies;
    private Integer pages;
}
