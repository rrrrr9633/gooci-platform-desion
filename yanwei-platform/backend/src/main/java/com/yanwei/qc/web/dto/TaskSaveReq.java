package com.yanwei.qc.web.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @ClassName TaskSaveReq
 * @Description 保存草稿：检验条件 + 实测值/锁定
 */
@Getter
@Setter
public class TaskSaveReq {
    private String equipment;
    private String temperature;
    private String humidity;
    private String inspector;
    private String inspectDate;
    private String note;
    private List<ItemSaveReq> items = new ArrayList<>();
}
