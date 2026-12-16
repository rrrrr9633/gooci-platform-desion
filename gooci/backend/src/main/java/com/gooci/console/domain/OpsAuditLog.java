package com.gooci.console.domain;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * @ClassName OpsAuditLog
 * @Description 厂商运营台审计日志。无删除位，禁止改写
 * @author GooCi
 * @date 2026-12-13
 */
@Getter
@Setter
@TableName("TS_OPS_AUDIT")
public class OpsAuditLog {

    @TableId("ID")
    private String id;

    @TableField("SEQ_NO")
    private Long seqNo;

    @TableField("OCCURRED_AT")
    private LocalDateTime occurredAt;

    @TableField("ACTOR_NAME")
    private String actorName;

    @TableField("ENTER_NAME")
    private String enterName;

    @TableField("TS_ENTER_ID")
    private String tsEnterId;

    @TableField("ACTION_NAME")
    private String actionName;

    @TableField("TARGET_TEXT")
    private String targetText;

    @TableField("RESULT_TEXT")
    private String resultText;

    @TableField("PREV_HASH")
    private String prevHash;

    @TableField("CHAIN_HASH")
    private String chainHash;

    @TableField("CRT_TIME")
    private LocalDateTime crtTime;
}
