package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * @ClassName FillOcrReq
 * @Description 从页图 OCR 抽字母。没有识别引擎就空列表
 */
@Getter
@Setter
public class FillOcrReq {
    private String imageKind;
    private String imageBody;
    private List<String> cols;
}
