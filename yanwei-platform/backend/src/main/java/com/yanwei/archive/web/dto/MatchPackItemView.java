package com.yanwei.archive.web.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class MatchPackItemView {
    private String dwgNo;
    private String note;
    private String partType;
    private Long docId;
    private Long tplId;
}
