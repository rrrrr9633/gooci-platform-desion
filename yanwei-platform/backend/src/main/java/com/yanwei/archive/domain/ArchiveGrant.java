package com.yanwei.archive.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ArchiveGrant
 * @Description 图号专项授权 TD_AR_GRANT
 */
@Getter
@Setter
@TableName("TD_AR_GRANT")
public class ArchiveGrant {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("TITLE")
    private String title;
    @TableField("USER_NAME")
    private String userName;
    @TableField("SCOPE")
    private String scope;
    @TableField("TAG")
    private String tag;
    @TableField("TAG_KIND")
    private String tagKind;
}
