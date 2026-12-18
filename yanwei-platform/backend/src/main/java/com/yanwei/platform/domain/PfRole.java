package com.yanwei.platform.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName PfRole
 * @Description 延伟身份角色 TD_PF_ROLE
 */
@Getter
@Setter
@TableName("TD_PF_ROLE")
public class PfRole {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("ROLE_CODE")
    private String roleCode;

    @TableField("ROLE_NAME")
    private String roleName;

    @TableField("ENTRIES")
    private String entries;

    @TableField("ADMIN_FLAG")
    private Integer adminFlag;

    @TableField("SORT_NO")
    private Integer sortNo;
}
