package com.yanwei.archive.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * @ClassName ArchiveSetting
 * @Description 图档包设置 TD_AR_SETTING
 */
@Getter
@Setter
@TableName("TD_AR_SETTING")
public class ArchiveSetting {

    @TableId(value = "SETTING_KEY", type = IdType.INPUT)
    private String settingKey;
    @TableField("SETTING_VAL")
    private String settingVal;
}
