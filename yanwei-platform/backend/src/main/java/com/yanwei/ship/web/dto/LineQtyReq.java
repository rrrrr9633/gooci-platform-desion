package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName LineQtyReq
 * @Description 草稿行本次发货数量
 */
@Getter
@Setter
public class LineQtyReq {
    private Long id;
    private Integer thisQty;
    private String batchNo;
}
