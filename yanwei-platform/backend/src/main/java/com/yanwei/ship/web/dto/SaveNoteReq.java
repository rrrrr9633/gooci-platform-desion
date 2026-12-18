package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName SaveNoteReq
 * @Description 保存发货单草稿
 */
@Getter
@Setter
public class SaveNoteReq {
    private String logistics;
    private String waybill;
    private String receiver;
    private String addr;
    private Boolean needCert;
    private Boolean needQc;
    private Boolean needMat;
    private List<LineQtyReq> lines = new ArrayList<>();
}
