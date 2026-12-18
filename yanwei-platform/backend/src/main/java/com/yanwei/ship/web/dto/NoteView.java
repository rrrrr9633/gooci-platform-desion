package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName NoteView
 * @Description 发货单对外字段
 */
@Getter
@Setter
public class NoteView {
    private Long id;
    private String shipNo;
    private String shipDate;
    private String status;
    private String logistics;
    private String waybill;
    private String receiver;
    private String addr;
    private String operator;
    private boolean fitOk;
    private boolean needCert;
    private boolean needQc;
    private boolean needMat;
    private String custLabel;
    private Integer totalQty;
    private Integer dwgCount;
    private String preview;
    /** 勾选后实际套用的已发布模板名 */
    private String certTpl;
    private String qcTpl;
    private String matTpl;
    private List<LineView> lines = new ArrayList<>();
}
