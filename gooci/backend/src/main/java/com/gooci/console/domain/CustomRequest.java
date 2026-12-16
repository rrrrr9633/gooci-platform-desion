package com.gooci.console.domain;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.gooci.console.common.BaseEntity;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName CustomRequest
 * @Description 定制需求池一条。同一件事多家租户提过只占一行，需求数是租户家数
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
@TableName("TM_CUSTOM_REQUEST")
public class CustomRequest extends BaseEntity {

    @TableField("REQ_NO")
    private String reqNo;

    @TableField("TOPIC_KEY")
    private String topicKey;

    @TableField("CONTENT")
    private String content;

    @TableField("ASKED_DATE")
    private String askedDate;

    @TableField("STATUS_FLAG")
    private String statusFlag;

    @TableField("ASK_COUNT")
    private Integer askCount;
}
