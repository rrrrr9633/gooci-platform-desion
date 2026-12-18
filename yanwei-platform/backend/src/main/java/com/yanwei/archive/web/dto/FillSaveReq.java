package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;
import java.util.Map;

/**
 * @ClassName FillSaveReq
 * @Description 保存模板：原图、锚点、规格行
 */
@Getter
@Setter
public class FillSaveReq {
    private Long docId;
    private String dwgNo;
    private String name;
    private String material;
    private String standard;
    private String imageKind;
    private String imageBody;
    private List<FillAnchorView> anchors;
    private List<String> cols;
    private List<FillSpecSave> specs;

    @Getter
    @Setter
    public static class FillSpecSave {
        private Long id;
        private String spec;
        private Integer qty;
        private Map<String, String> values;
        private Integer sortNo;
    }
}
