package com.yanwei.order.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName LineReq
 * @Description 明细行写入
 */
@Getter
@Setter
public class LineReq {
    private String dwgNo;
    private String name;
    private String spec;
    private String material;
    private String upgradeMat;
    private String heat;
    private Integer qty;
    private String dueDate;
    private String dwgVer;
    private String dwgState;
    private Integer conf;
}
