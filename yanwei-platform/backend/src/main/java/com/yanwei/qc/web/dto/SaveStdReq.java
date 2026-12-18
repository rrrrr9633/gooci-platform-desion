package com.yanwei.qc.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName SaveStdReq
 * @Description 保存当前牌号×产品类型的区间行
 */
@Getter
@Setter
public class SaveStdReq {
    private String gradeCode;
    private String prodType;
    private List<StdRowView> rows = new ArrayList<>();
}
