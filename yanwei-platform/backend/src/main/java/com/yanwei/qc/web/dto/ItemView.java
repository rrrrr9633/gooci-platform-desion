package com.yanwei.qc.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * @ClassName ItemView
 * @Description 检验项目实测行
 */
@Getter
@Setter
public class ItemView {
    private Long id;
    private Integer lineNo;
    private String itemName;
    private String unit;
    private String stdText;
    private BigDecimal loVal;
    private BigDecimal hiVal;
    private Integer decPlaces;
    private String stdRef;
    private String v1;
    private String v2;
    private String v3;
    private boolean lock1;
    private boolean lock2;
    private boolean lock3;
    private String judge;
}
