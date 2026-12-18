package com.yanwei.qc.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName TplSaveReq
 * @Description 保存 / 新建 / 另存模板
 */
@Getter
@Setter
public class TplSaveReq {
    private String tplName;
    private String rptType;
    private String company;
    private String title;
    private String layoutJson;
}
