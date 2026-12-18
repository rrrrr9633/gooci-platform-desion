package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * @ClassName FillTplView
 * @Description 填参模板（原图 + 锚点 + 规格表）
 */
@Getter
@Setter
public class FillTplView {
    private Long id;
    private Long docId;
    private Integer verNo;
    private boolean current;
    private String tplCode;
    private String dwgNo;
    private String name;
    private String material;
    private String standard;
    private String imageKind;
    private String imageBody;
    private List<FillAnchorView> anchors;
    private List<String> cols;
    private List<FillSpecView> specs;
    private String status;
    private String operator;
    private String updatedAt;
}
