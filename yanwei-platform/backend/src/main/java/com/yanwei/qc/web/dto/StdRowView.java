package com.yanwei.qc.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * @ClassName StdRowView
 * @Description 区间表一行
 */
@Getter
@Setter
public class StdRowView {
    private Long id;
    private String itemName;
    private String unit;
    private String stdRef;
    private BigDecimal loVal;
    private BigDecimal hiVal;
    private Integer decPlaces;
    private String margin;
    private Boolean autoGen;
}
