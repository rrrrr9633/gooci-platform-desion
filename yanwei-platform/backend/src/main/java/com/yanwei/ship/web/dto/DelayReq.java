package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName DelayReq
 * @Description 行交期延后
 */
@Getter
@Setter
public class DelayReq {
    private String dueDate;
    private String note;
}
