package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName DocCreateReq
 * @Description 新增图档（上传向导确认后入库）
 */
@Getter
@Setter
public class DocCreateReq {
    private String dwgNo;
    private String name;
    private String version;
    private String secret;
    private String category;
}
