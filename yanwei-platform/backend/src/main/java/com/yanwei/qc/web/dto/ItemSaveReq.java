package com.yanwei.qc.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ItemSaveReq
 * @Description 实测值回写
 */
@Getter
@Setter
public class ItemSaveReq {
    private Long id;
    private String v1;
    private String v2;
    private String v3;
    private Boolean lock1;
    private Boolean lock2;
    private Boolean lock3;
}
