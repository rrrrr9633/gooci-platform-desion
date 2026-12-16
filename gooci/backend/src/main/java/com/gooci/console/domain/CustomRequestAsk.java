package com.gooci.console.domain;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.gooci.console.common.BaseEntity;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName CustomRequestAsk
 * @Description 某租户提过某条定制需求。回流申请只能从这里转，不能平台代提
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
@TableName("TM_CUSTOM_REQUEST_ASK")
public class CustomRequestAsk extends BaseEntity {

    @TableField("TM_CUSTOM_REQUEST_ID")
    private String requestId;
}
