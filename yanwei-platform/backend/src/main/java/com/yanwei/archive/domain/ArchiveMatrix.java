package com.yanwei.archive.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ArchiveMatrix
 * @Description 角色×密级 TD_AR_MATRIX
 */
@Getter
@Setter
@TableName("TD_AR_MATRIX")
public class ArchiveMatrix {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("ROLE_NAME")
    private String roleName;
    @TableField("SECRET_LEVEL")
    private String secretLevel;
    @TableField("CAN_VIEW")
    private Integer canView;
    @TableField("CAN_DL")
    private Integer canDl;
    @TableField("CAN_PRINT")
    private Integer canPrint;
    @TableField("CAN_OUT")
    private Integer canOut;
}
