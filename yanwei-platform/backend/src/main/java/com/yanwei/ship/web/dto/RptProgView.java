package com.yanwei.ship.web.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName RptProgView
 * @Description 报告类型完成进度
 */
@Getter
@Setter
public class RptProgView {
    private String type;
    private Integer done;
    private Integer total;
}
