package com.yanwei.platform.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName PfActor
 * @Description 从谷器跳进来的人 TD_PF_ACTOR，不是本系统登录号
 */
@Getter
@Setter
@TableName("TD_PF_ACTOR")
public class PfActor {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("GOOCI_UID")
    private String goociUid;

    @TableField("DISPLAY_NAME")
    private String displayName;

    @TableField("MOBILE")
    private String mobile;

    @TableField("JOB_TITLE")
    private String jobTitle;

    @TableField("ENTER_ID")
    private String enterId;

    @TableField("ROLE_CODES")
    private String roleCodes;

    @TableField("LAST_ENTRY")
    private String lastEntry;

    @TableField("LAST_SEEN")
    private LocalDateTime lastSeen;
}
